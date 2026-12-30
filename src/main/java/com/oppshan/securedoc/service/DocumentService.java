package com.oppshan.securedoc.service;

import com.oppshan.securedoc.dto.DocumentDownloadView;
import com.oppshan.securedoc.dto.RequestDetailView;
import com.oppshan.securedoc.exception.BusinessException;
import com.oppshan.securedoc.exception.MessageCode;
import com.oppshan.securedoc.model.Document;
import com.oppshan.securedoc.model.Request;
import com.oppshan.securedoc.model.Staff;
import com.oppshan.securedoc.pki.api.DocumentSigner;
import com.oppshan.securedoc.pki.api.PkiException;
import com.oppshan.securedoc.pki.api.SignRequest;
import com.oppshan.securedoc.pki.api.SignatureResult;
import com.oppshan.securedoc.repository.DocumentRepository;
import com.oppshan.securedoc.repository.RequestRepository;
import com.oppshan.securedoc.repository.StaffRepository;
import io.quarkus.narayana.jta.runtime.TransactionConfiguration;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;
import org.jboss.logging.Logger;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.Optional;
import java.util.UUID;

/**
 * Owns the issued-document lifecycle: turning a staff approval into a
 * signed {@link Document} tied 1:1 to a {@link Request}, and serving the
 * saved bytes back to {@code RequestDocumentServlet}. Sits alongside
 * {@link RequestService} (which owns request state) -- the approval flow
 * straddles both, and {@link #issueForRequest} runs it in one transaction
 * so a half-issued request can never appear in the table.
 *
 * <p>Issuing renders the request's template, stamps the verification QR code
 * on it ({@link VerificationStamp}), adds a PAdES signature field
 * ({@link PdfSignatureField}) and has the pki module sign the bytes that
 * field covers with a fresh leaf certificate ({@link DocumentSigner}). The
 * signature goes into the PDF, so PDF readers show it, and into
 * {@code digital_signature}; {@code file_hash} covers the signed PDF.
 */
@ApplicationScoped
public class DocumentService {

    /**
     * LibreOffice renders inside the issuing transaction and may take up to
     * {@code securedoc.libreoffice.timeout-seconds}.
     */
    static final int ISSUE_TIMEOUT_SECONDS = 180;

    private final RequestRepository requestRepository;

    private final StaffRepository staffRepository;

    private final DocumentRepository documentRepository;

    private final DocumentGenerationService generationService;

    private final VerificationStamp verificationStamp;

    private final PdfSignatureField pdfSignatureField;

    private final DocumentSigner documentSigner;

    private final RequestService requestService;

    private final Logger logger;

    @Inject
    public DocumentService(RequestRepository requestRepository,
                           StaffRepository staffRepository,
                           DocumentRepository documentRepository,
                           DocumentGenerationService generationService,
                           VerificationStamp verificationStamp,
                           PdfSignatureField pdfSignatureField,
                           DocumentSigner documentSigner,
                           RequestService requestService,
                           Logger logger) {
        this.requestRepository = requestRepository;
        this.staffRepository = staffRepository;
        this.documentRepository = documentRepository;
        this.generationService = generationService;
        this.verificationStamp = verificationStamp;
        this.pdfSignatureField = pdfSignatureField;
        this.documentSigner = documentSigner;
        this.requestService = requestService;
        this.logger = logger;
    }

    /**
     * Approves {@code requestId} on behalf of {@code issuedById}: renders
     * and stamps the PDF, signs it inside the PDF, persists a {@link Document} row, and
     * flips the request to {@link Request.Status#COMPLETED} with
     * {@code processedBy} stamped. The writes commit together, so the
     * request table never shows a COMPLETED row without a matching document
     * (or vice versa). The PDF's date, {@code issued_at} and
     * {@code signed_at} are one instant.
     *
     * <p>Idempotent: if a Document for the request already exists, returns
     * {@code true} without re-issuing. Tenant-scoped via
     * {@link RequestService#getDetail(UUID, UUID)} -- a wrong-org caller
     * gets {@code false} even if the request id is valid elsewhere. A
     * completed or rejected request, or an unknown staff id, also gets
     * {@code false}.
     *
     * @throws BusinessException {@code DOCUMENT_RENDER_FAILED} when the
     *                           template can't be rendered,
     *                           {@code SIGNING_NOT_SET_UP} when the
     *                           organization hasn't set signing up, or
     *                           {@code SIGNING_UNAVAILABLE} when its signing
     *                           key can't be used; nothing is written
     */
    @Transactional
    @TransactionConfiguration(timeout = ISSUE_TIMEOUT_SECONDS)
    public boolean issueForRequest(UUID requestId, UUID organizationId, UUID issuedById) {
        if (requestId == null || organizationId == null || issuedById == null) {
            return false;
        }
        if (documentRepository.countByRequestId(requestId) > 0L) {
            logger.debugf("Document for request %s already issued -- skipping", requestId);
            return true;
        }
        final var issuance = loadIssuance(requestId, organizationId, issuedById).orElse(null);
        if (issuance == null) {
            return false;
        }

        final var issuedAt = Instant.now().truncatedTo(ChronoUnit.SECONDS);
        final var verificationToken = UUID.randomUUID().toString();
        final var stampedPdf = renderAndStamp(issuance.detail(), verificationToken, issuedAt);
        try (final var preparedSignature = pdfSignatureField.prepare(stampedPdf,
                issuance.detail().getReferenceNumber(), issuance.staff().getFullName(), issuedAt)) {
            final var signature = sign(issuance, organizationId, preparedSignature.signedContentDigest(), issuedAt);
            final var document = saveSigned(issuance, preparedSignature, verificationToken, signature);
            complete(issuance);

            logger.infof("Issued document %s (request %s, file_hash=%s, %d bytes, leaf %s)",
                    document.getId(), requestId, document.getFileHash(), document.getFileSize(),
                    signature.leafCertificateId());
        }
        return true;
    }

    /**
     * Read-only fetch for the document servlet. Returns the bytes + filename
     * for the issued document attached to {@code requestId}, scoped to
     * {@code organizationId} so cross-tenant guessing returns empty.
     */
    @Transactional
    public Optional<DocumentDownloadView> findDownloadForRequest(UUID requestId, UUID organizationId) {
        if (requestId == null || organizationId == null) {
            return Optional.empty();
        }
        return documentRepository.findByRequestIdAndOrganizationId(requestId, organizationId)
                .map(Document::toDownloadView);
    }

    /**
     * The request and the approving staff, when the request is visible to
     * the organization and still open.
     */
    private Optional<Issuance> loadIssuance(UUID requestId, UUID organizationId, UUID issuedById) {
        final var detail = requestService.getDetail(requestId, organizationId).orElse(null);
        if (detail == null) {
            logger.debugf("Issuance rejected -- request %s not visible to organization %s",
                    requestId, organizationId);
            return Optional.empty();
        }
        if (!detail.isActionable()) {
            logger.debugf("Issuance rejected -- request %s is %s", requestId, detail.getStatus());
            return Optional.empty();
        }
        final var request = requestRepository.findById(requestId).orElse(null);
        if (request == null) {
            return Optional.empty();
        }
        final var staff = staffRepository.findById(issuedById).orElse(null);
        if (staff == null) {
            logger.warnf("Issuance rejected -- issuing staff %s not found", issuedById);
            return Optional.empty();
        }
        return Optional.of(new Issuance(detail, request, staff));
    }

    private byte[] renderAndStamp(RequestDetailView detail, String verificationToken, Instant issuedAt) {
        final var renderedPdf = generationService.generate(detail, issuedAt);
        return verificationStamp.stamp(renderedPdf, verificationToken, detail.getReferenceNumber());
    }

    /**
     * Signs the digest of what the PDF's signature field covers, naming the
     * approving staff in the leaf. Refusals the organization can act on
     * become {@link BusinessException}s; other failures pass through
     * unchanged.
     */
    private SignatureResult sign(Issuance issuance, UUID organizationId, byte[] signedContentDigest,
                                 Instant signedAt) {
        final var signRequest = new SignRequest(organizationId, signedContentDigest,
                issuance.detail().getReferenceNumber(), issuance.staff().getFullName(), signedAt);
        try {
            return documentSigner.sign(signRequest);
        } catch (PkiException pkiException) {
            final var messageCode = messageCodeFor(pkiException.getCode());
            if (messageCode == null) {
                throw pkiException;
            }
            logger.debugf("Signing request %s refused: %s", issuance.request().getId(), pkiException.getCode());
            throw BusinessException.signingRefused(messageCode, pkiException);
        }
    }

    private static MessageCode messageCodeFor(PkiException.Code code) {
        return switch (code) {
            case NOT_SET_UP -> MessageCode.SIGNING_NOT_SET_UP;
            case ROOT_NOT_CONFIGURED, INTERMEDIATE_UNUSABLE -> MessageCode.SIGNING_UNAVAILABLE;
            case ALREADY_SET_UP, UNKNOWN_CERTIFICATE, ALREADY_REVOKED, REASON_NOT_ALLOWED,
                 INVALID_COMPROMISE_TIME -> null;
        };
    }

    /**
     * Writes the signature into the PDF and saves the document. The leaf is
     * already committed by the pki module, so a failure here leaves a leaf
     * that signs nothing stored; its id is logged.
     */
    private Document saveSigned(Issuance issuance,
                                PreparedPdfSignature preparedSignature,
                                String verificationToken,
                                SignatureResult signature) {
        try {
            final var signedPdf = preparedSignature.complete(signature.cmsSignature());
            return saveDocument(issuance, signedPdf, verificationToken, signature);
        } catch (RuntimeException exception) {
            logger.warnf("Saving the document for request %s failed; leaf %s signs nothing stored",
                    issuance.request().getId(), signature.leafCertificateId());
            throw exception;
        }
    }

    private Document saveDocument(Issuance issuance,
                                  byte[] pdfBytes,
                                  String verificationToken,
                                  SignatureResult signature) {
        final var document = new Document()
                .setRequest(issuance.request())
                .setIssuedBy(issuance.staff())
                .setFileName(buildFileName(issuance.detail()))
                .setDocumentData(pdfBytes)
                .setFileSize(pdfBytes.length)
                .setFileHash(DocumentHash.sha256Hex(pdfBytes))
                .setDigitalSignature(Base64.getEncoder().encodeToString(signature.cmsSignature()))
                .setCertificateId(signature.leafCertificateId())
                .setVerificationToken(verificationToken)
                .setIssuedAt(signature.signedAt())
                .setSignedAt(signature.signedAt());
        documentRepository.insertWithSession(document);
        return document;
    }

    private void complete(Issuance issuance) {
        issuance.request().setStatus(Request.Status.COMPLETED).setProcessedBy(issuance.staff());
        requestRepository.updateWithSession(issuance.request());
    }

    private static String buildFileName(RequestDetailView detail) {
        final var rawName = detail.getDocumentName() == null ? "Document" : detail.getDocumentName();
        final var safeName = rawName.replaceAll("[\\\\/:*?\"<>|]", "_").trim();
        final var fullName = safeName + " - " + detail.getReferenceNumber() + ".pdf";
        return fullName.length() > 255 ? fullName.substring(0, 251) + ".pdf" : fullName;
    }

    /**
     * What issuing needs about one approval.
     */
    private record Issuance(RequestDetailView detail, Request request, Staff staff) {
    }
}
