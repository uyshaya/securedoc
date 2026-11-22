package com.oppshan.securedoc.service;

import com.oppshan.securedoc.dto.DocumentTemplateView;
import com.oppshan.securedoc.dto.TemplateContentView;
import com.oppshan.securedoc.exception.BusinessException;
import com.oppshan.securedoc.model.DocumentTemplate;
import com.oppshan.securedoc.repository.DocumentTemplateRepository;
import com.oppshan.securedoc.repository.OrganizationRepository;
import jakarta.annotation.Nullable;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import org.jboss.logging.Logger;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.List;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Admin-driven CRUD for {@link DocumentTemplate}, scoped to the calling
 * admin's active organization. All write methods require the org id so
 * the caller (bean / servlet) can never operate on another tenant's row.
 */
@ApplicationScoped
public class TemplateManagementService {

    private static final String MIME_PDF = "application/pdf";

    private static final String MIME_DOCX = DocumentGenerationService.MIME_DOCX;

    private final DocumentTemplateRepository templateRepo;

    private final OrganizationRepository organizationRepo;

    private final DocxMarkerSubstitutor docxSubstitutor;

    private final LibreOfficeConverter libreOfficeConverter;

    private final Logger logger;

    @Inject
    public TemplateManagementService(DocumentTemplateRepository templateRepo,
                                     OrganizationRepository organizationRepo,
                                     DocxMarkerSubstitutor docxSubstitutor,
                                     LibreOfficeConverter libreOfficeConverter,
                                     Logger logger) {
        this.templateRepo = templateRepo;
        this.organizationRepo = organizationRepo;
        this.docxSubstitutor = docxSubstitutor;
        this.libreOfficeConverter = libreOfficeConverter;
        this.logger = logger;
    }

    @Transactional
    public List<DocumentTemplateView> listByOrganization(@Nullable UUID organizationId) {
        logger.tracef("Listing active templates in organization %s", organizationId);
        if (organizationId == null) {
            return List.of();
        }

        return templateRepo.listActiveByOrganizationId(organizationId).stream()
                .map(DocumentTemplate::toView)
                .toList();
    }

    @Transactional
    public DocumentTemplateView createTemplate(@NotNull UUID organizationId,
                                               @NotBlank String name,
                                               @Nullable String description,
                                               @NotNull DocumentTemplate.DocType docType,
                                               @NotNull byte[] data,
                                               @Nullable String mimeType) {
        logger.tracef("Creating template %s (%s, %d bytes, %s) in organization %s",
                name, docType, data == null ? 0 : data.length, mimeType, organizationId);
        final var organization = organizationRepo.findById(organizationId)
                .orElseThrow(() -> BusinessException.unknownOrganization(organizationId));

        // Trust the file's own bytes over the browser-supplied content type,
        // which is unreliable for .docx (often "application/octet-stream").
        if (!isDocx(data)) {
            logger.debugf("Rejected template upload -- not a Word document (declared %s)", mimeType);
            throw BusinessException.templateUploadUnsupportedFormat();
        }
        validateMarkers(data);

        final var template = new DocumentTemplate()
                .setOrganization(organization)
                .setName(name.trim())
                .setDescription(description == null ? null : description.trim())
                .setDocType(docType)
                .setTemplateData(data)
                .setMimeType(MIME_DOCX)
                .setActive(true);
        templateRepo.insertWithSession(template);
        logger.debugf("Created document template %s (%s) in organization %s",
                template.getId(), docType, organizationId);
        return template.toView();
    }

    /**
     * Classifies the upload by its bytes: a Word {@code .docx} is a ZIP (signature
     * {@code PK}) holding a {@code word/document.xml} entry. PDFs,
     * legacy {@code .doc} files and everything else are rejected.
     */
    private static boolean isDocx(byte[] data) {
        if (data == null || data.length < 4) {
            return false;
        }
        return data[0] == 'P' && data[1] == 'K' && data[2] == 0x03 && data[3] == 0x04 && hasWordDocumentEntry(data);
    }

    private static boolean hasWordDocumentEntry(byte[] data) {
        try (final var zip = new ZipInputStream(new ByteArrayInputStream(data))) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                if (entry.getName().equals("word/document.xml")) {
                    return true;
                }
            }
        } catch (IOException ignored) {
            return false;
        }
        return false;
    }

    /**
     * Rejects a template that would issue useless documents: one with no
     * {@code {{token}}} markers at all (author left fill-in blanks instead of
     * markers) or one referencing tokens this system cannot fill. Catching it
     * here means the failure surfaces to the admin at upload time rather than
     * silently producing a blank certificate at issuance.
     */
    private void validateMarkers(byte[] data) {
        final List<String> tokenNames;
        try {
            tokenNames = docxSubstitutor.detectTokenNames(data);
        } catch (IllegalArgumentException notReadable) {
            logger.debugf("Rejected template upload -- unreadable Word document");
            throw BusinessException.templateUploadUnreadableDocx();
        }

        if (tokenNames.isEmpty()) {
            logger.debugf("Rejected template upload -- no {{token}} markers detected");
            throw BusinessException.templateUploadNoMarkers(TemplatePlaceholder.tokenVocabulary());
        }

        final var unknownTokens = tokenNames.stream()
                .filter(tokenName -> !TemplatePlaceholder.isKnownToken(tokenName))
                .map(tokenName -> "{{" + tokenName + "}}")
                .toList();
        if (!unknownTokens.isEmpty()) {
            logger.debugf("Rejected template upload -- unknown markers %s", unknownTokens);
            throw BusinessException.templateUploadUnknownMarkers(
                    String.join(", ", unknownTokens), TemplatePlaceholder.tokenVocabulary());
        }
    }

    /**
     * Hard-delete. Caller passes the active org id so a request for a row
     * belonging to a different tenant is silently no-op'd.
     */
    @Transactional
    public void deleteTemplate(@Nullable UUID organizationId, @Nullable UUID templateId) {
        logger.tracef("Deleting template %s on behalf of organization %s", templateId, organizationId);
        if (organizationId == null || templateId == null) {
            return;
        }

        final var match = templateRepo.findById(templateId);
        if (match.isEmpty()) {
            logger.debugf("Skipped deleting template %s -- not found", templateId);
            return;
        }

        if (!match.get().getOrganization().getId().equals(organizationId)) {
            logger.debugf("Skipped deleting template %s -- caller organization %s does not own it (belongs to %s)",
                    templateId, organizationId, match.get().getOrganization().getId());
            return;
        }

        templateRepo.deleteById(templateId);
        logger.debugf("Deleted document template %s in organization %s", templateId, organizationId);
    }

    /**
     * Loads a template for the preview servlet. A Word template is rendered
     * to PDF (markers still visible) so the browser can show it inline; if
     * LibreOffice is unavailable the raw {@code .docx} is returned instead and
     * the browser downloads it. Returns {@code null} if the row doesn't exist
     * or belongs to a different organization than the caller's active one.
     */
    @Transactional
    @Nullable
    public TemplateContentView loadForPreview(@Nullable UUID organizationId, @Nullable UUID templateId) {
        logger.tracef("Loading template %s for preview on behalf of organization %s", templateId, organizationId);
        if (organizationId == null || templateId == null) {
            return null;
        }

        return templateRepo.findById(templateId)
                .filter(template -> template.getOrganization().getId().equals(organizationId))
                .map(template -> new TemplateContentView(template.getTemplateData(), template.getName(), template.getMimeType()))
                .map(this::renderPreview)
                .orElse(null);
    }

    private TemplateContentView renderPreview(TemplateContentView content) {
        if (!MIME_DOCX.equals(content.mimeType())) {
            return content;
        }
        try {
            final var pdfBytes = libreOfficeConverter.convertToPdf(content.data());
            return new TemplateContentView(pdfBytes, content.fileName(), MIME_PDF);
        } catch (IllegalStateException conversionFailure) {
            logger.warnf(conversionFailure, "Could not render template %s to PDF for preview -- serving the .docx",
                    content.fileName());
            return content;
        }
    }

}
