package com.oppshan.securedoc.service;

import com.oppshan.securedoc.dto.DocumentVerificationView;
import com.oppshan.securedoc.dto.DocumentVerificationView.Result;
import com.oppshan.securedoc.model.Document;
import com.oppshan.securedoc.pki.api.SignatureStatus;
import com.oppshan.securedoc.pki.api.SignatureVerifier;
import com.oppshan.securedoc.pki.api.VerificationOutcome;
import com.oppshan.securedoc.pki.api.VerifyRequest;
import com.oppshan.securedoc.repository.DocumentRepository;
import jakarta.annotation.Nullable;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;
import org.jboss.logging.Logger;

import java.util.Locale;
import java.util.Optional;

/**
 * Verifier-portal checks for issued documents. No authentication: a
 * verifier scans the QR code (its token) or types the reference number.
 *
 * <p>Checks run in order and the first failure is the result:
 * <ol>
 *     <li>re-hash {@code document_data} against the {@code file_hash}
 *     recorded at issuance, else {@code TAMPERED};</li>
 *     <li>a document from before signing existed (no {@code certificate_id})
 *     stops here as {@code UNSIGNED};</li>
 *     <li>read the signature embedded in the PDF ({@link PdfSignatureReader}),
 *     else {@code INVALID_SIGNATURE};</li>
 *     <li>have the pki module check it against the document's leaf, chain
 *     and revocation ({@link SignatureVerifier}).</li>
 * </ol>
 */
@ApplicationScoped
public class VerificationService {

    private final DocumentRepository documentRepository;

    private final PdfSignatureReader pdfSignatureReader;

    private final SignatureVerifier signatureVerifier;

    private final Logger logger;

    @Inject
    public VerificationService(DocumentRepository documentRepository,
                               PdfSignatureReader pdfSignatureReader,
                               SignatureVerifier signatureVerifier,
                               Logger logger) {
        this.documentRepository = documentRepository;
        this.pdfSignatureReader = pdfSignatureReader;
        this.signatureVerifier = signatureVerifier;
        this.logger = logger;
    }

    /**
     * Checks the issued document for {@code referenceNumber}. Returns empty
     * when the reference is blank, unknown, or belongs to a request with no
     * issued document (pending or rejected), so a verifier learns nothing
     * about requests that never produced a document.
     */
    @Transactional
    public Optional<DocumentVerificationView> verifyByReference(@Nullable String referenceNumber) {
        logger.tracef("Verifying document by reference %s", referenceNumber);
        if (referenceNumber == null || referenceNumber.isBlank()) {
            return Optional.empty();
        }
        // References are lowercase UUID strings; verifiers may retype them in uppercase.
        final var normalized = referenceNumber.trim().toLowerCase(Locale.ROOT);
        return documentRepository.findByReferenceNumber(normalized).flatMap(this::verify);
    }

    /**
     * Checks the issued document whose QR code holds
     * {@code verificationToken}. Returns empty when the token is blank or
     * unknown.
     */
    @Transactional
    public Optional<DocumentVerificationView> verifyByToken(@Nullable String verificationToken) {
        logger.tracef("Verifying document by token");
        if (verificationToken == null || verificationToken.isBlank()) {
            return Optional.empty();
        }
        return documentRepository.findByVerificationToken(verificationToken.trim()).flatMap(this::verify);
    }

    private Optional<DocumentVerificationView> verify(Document document) {
        return documentRepository.findVerificationDetailsByDocumentId(document.getId())
                .map(details -> withResult(details, document));
    }

    private DocumentVerificationView withResult(DocumentVerificationView details, Document document) {
        if (!hashMatches(document)) {
            return details.setResult(Result.TAMPERED);
        }
        if (document.getCertificateId() == null) {
            logger.debugf("Document %s predates signing", document.getId());
            return details.setResult(Result.UNSIGNED);
        }
        final var outcome = checkSignature(document);
        logger.debugf("Document %s verified: %s", document.getId(), outcome.status());
        return details.setResult(resultFor(outcome.status())).setApproverName(outcome.approverName());
    }

    private boolean hashMatches(Document document) {
        final var recomputedHash = DocumentHash.sha256Hex(document.getDocumentData());
        if (recomputedHash.equalsIgnoreCase(document.getFileHash())) {
            return true;
        }
        logger.warnf("Document %s failed integrity check -- stored file_hash=%s, recomputed=%s",
                document.getId(), document.getFileHash(), recomputedHash);
        return false;
    }

    /**
     * A signed document needs its signing time and its organization; a row
     * missing either can't be checked, so its signature doesn't count.
     */
    private VerificationOutcome checkSignature(Document document) {
        final var embeddedSignature = pdfSignatureReader.read(document.getDocumentData()).orElse(null);
        final var organizationId = documentRepository.findOrganizationIdByDocumentId(document.getId()).orElse(null);
        if (embeddedSignature == null || document.getSignedAt() == null || organizationId == null) {
            logger.warnf("Document %s has a leaf but can't be checked (embedded signature read: %s,"
                    + " signed_at: %s, organization: %s)", document.getId(), embeddedSignature != null,
                    document.getSignedAt(), organizationId);
            return VerificationOutcome.failed(SignatureStatus.INVALID_SIGNATURE);
        }
        return signatureVerifier.verify(new VerifyRequest(organizationId, document.getCertificateId(),
                embeddedSignature.signedContentDigest(), embeddedSignature.cmsSignature(),
                document.getSignedAt()));
    }

    private static Result resultFor(SignatureStatus status) {
        return switch (status) {
            case VALID -> Result.VALID;
            case INVALID_SIGNATURE -> Result.INVALID_SIGNATURE;
            case UNTRUSTED -> Result.UNTRUSTED;
            case REVOKED -> Result.REVOKED;
        };
    }
}
