package com.oppshan.securedoc.service;

import com.oppshan.securedoc.dto.RequestDetailView;
import com.oppshan.securedoc.exception.BusinessException;
import com.oppshan.securedoc.model.DocumentTemplate;
import com.oppshan.securedoc.repository.DocumentTemplateRepository;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;
import org.jboss.logging.Logger;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.Map;

/**
 * Generates the PDF bytes for an issued document. Templates are Word
 * {@code .docx} files: {@link DocxMarkerSubstitutor} fills the
 * {@code {{tokenName}}} markers with values projected from
 * {@link RequestDetailView} so long values reflow the surrounding text, then
 * {@link LibreOfficeConverter} renders the filled document to PDF. The PDF is
 * then stamped, hashed and signed by {@link DocumentService} -- residents
 * never receive the editable Word file.
 *
 * <p>Any problem (no template, an empty or non-{@code .docx} template, a
 * LibreOffice failure) throws {@link BusinessException#documentRenderFailed},
 * so nothing unsigned or half-rendered is ever issued.
 */
@ApplicationScoped
public class DocumentGenerationService {

    // Marker-substitution values get a localised, human-readable date. The
    // resident-facing audience is Philippine barangay offices, so the
    // active zone is Asia/Manila regardless of where the JVM is hosted.
    private static final DateTimeFormatter ISSUED_AT_FORMATTER = DateTimeFormatter
            .ofPattern("dd MMMM yyyy")
            .withZone(ZoneId.of("Asia/Manila"));

    static final String MIME_DOCX = "application/vnd.openxmlformats-officedocument.wordprocessingml.document";

    private final DocumentTemplateRepository templateRepository;

    private final DocxMarkerSubstitutor docxSubstitutor;

    private final LibreOfficeConverter libreOfficeConverter;

    private final ResidentDirectoryService residentDirectory;

    private final Logger logger;

    @Inject
    public DocumentGenerationService(DocumentTemplateRepository templateRepository,
                                     DocxMarkerSubstitutor docxSubstitutor,
                                     LibreOfficeConverter libreOfficeConverter,
                                     ResidentDirectoryService residentDirectory,
                                     Logger logger) {
        this.templateRepository = templateRepository;
        this.docxSubstitutor = docxSubstitutor;
        this.libreOfficeConverter = libreOfficeConverter;
        this.residentDirectory = residentDirectory;
        this.logger = logger;
    }

    /**
     * Renders the request's template to PDF.
     *
     * @param issuedAt the issue time, printed as the document's date
     * @throws BusinessException {@code DOCUMENT_RENDER_FAILED} when the
     *                           template is missing, empty or not a Word
     *                           document, or LibreOffice fails
     */
    @Transactional
    public byte[] generate(RequestDetailView request, Instant issuedAt) {
        final var template = requireDocxTemplate(request);
        return renderFromTemplate(request, template.getTemplateData(), issuedAt);
    }

    private DocumentTemplate requireDocxTemplate(RequestDetailView request) {
        final var templateId = request.getTemplateId();
        if (templateId == null) {
            logger.warnf("Request %s has no template", request.getReferenceNumber());
            throw BusinessException.documentRenderFailed(request.getReferenceNumber());
        }

        final var template = templateRepository.findById(templateId).orElse(null);
        if (template == null || template.getTemplateData() == null || template.getTemplateData().length == 0) {
            logger.warnf("Template %s for request %s is missing or empty", templateId, request.getReferenceNumber());
            throw BusinessException.documentRenderFailed(request.getReferenceNumber());
        }

        if (!MIME_DOCX.equals(template.getMimeType())) {
            logger.warnf("Template for request %s is %s, not a Word document",
                    request.getReferenceNumber(), template.getMimeType());
            throw BusinessException.documentRenderFailed(request.getReferenceNumber());
        }
        return template;
    }

    /**
     * Fills a Word {@code .docx} template with the request's values and
     * renders it to PDF with LibreOffice.
     */
    private byte[] renderFromTemplate(RequestDetailView request, byte[] templateBytes, Instant issuedAt) {
        try {
            final var filledDocx = docxSubstitutor.substitute(templateBytes, buildValueMap(request, issuedAt));
            final var pdfBytes = libreOfficeConverter.convertToPdf(filledDocx);
            logger.debugf("Rendered docx template for request %s (%d bytes PDF)",
                    request.getReferenceNumber(), pdfBytes.length);
            return pdfBytes;
        } catch (RuntimeException failure) {
            logger.warnf(failure, "docx render failed for request %s", request.getReferenceNumber());
            throw BusinessException.documentRenderFailed(failure, request.getReferenceNumber());
        }
    }

    Map<String, String> buildValueMap(RequestDetailView detail, Instant issuedAt) {
        final Map<String, String> values = new HashMap<>();
        putIfNotBlank(values, TemplatePlaceholder.RESIDENT_NAME.token(), detail.getFullName());
        putIfNotBlank(values, TemplatePlaceholder.REFERENCE_NUMBER.token(), detail.getReferenceNumber());
        putIfNotBlank(values, TemplatePlaceholder.DATE_ISSUED.token(), ISSUED_AT_FORMATTER.format(issuedAt));
        putIfNotBlank(values, TemplatePlaceholder.REQUEST_REASON.token(), purposeOf(detail));
        putIfNotBlank(values, TemplatePlaceholder.DOCUMENT_NAME.token(), detail.getDocumentName());
        putIfNotBlank(values, TemplatePlaceholder.ORGANIZATION_NAME.token(), detail.getOrganizationName());
        putResidentAddress(values, detail);
        return values;
    }

    /**
     * Fills {@code residentAddress} with the street-level address the resident
     * typed, which staff checked against the masterlist before approving --
     * the same way name and birth date come from the submission. Requests
     * submitted before the address was collected fall back to the masterlist
     * row; a miss there leaves the marker visible, a deliberate signal that
     * the data is missing.
     */
    private void putResidentAddress(Map<String, String> values, RequestDetailView detail) {
        final var token = TemplatePlaceholder.RESIDENT_ADDRESS.token();
        final var streetAddress = detail.getStreetAddress();
        if (!streetAddress.isBlank()) {
            values.put(token, streetAddress);
            return;
        }

        residentDirectory.findMatchForRequester(
                        detail.getOrganizationId(),
                        detail.getFirstName(),
                        detail.getLastName(),
                        detail.getDateOfBirth())
                .ifPresent(resident -> putIfNotBlank(values, token, resident.getAddress()));
    }

    private static void putIfNotBlank(Map<String, String> values, String key, String value) {
        if (value != null && !value.isBlank()) {
            values.put(key, value);
        }
    }

    private static String purposeOf(RequestDetailView request) {
        final var purpose = request.getPurpose();
        final var otherPurpose = request.getOtherPurpose();
        if (otherPurpose != null && !otherPurpose.isBlank()) {
            if (purpose == null || purpose.isBlank()) {
                return otherPurpose;
            }
            return purpose + " (" + otherPurpose + ")";
        }
        return purpose;
    }
}
