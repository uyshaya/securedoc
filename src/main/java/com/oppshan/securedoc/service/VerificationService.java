package com.oppshan.securedoc.service;

import com.oppshan.securedoc.dto.DocumentVerificationView;
import com.oppshan.securedoc.repository.DocumentRepository;
import jakarta.annotation.Nullable;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;
import org.jboss.logging.Logger;

import java.util.Locale;
import java.util.Optional;

/**
 * Verifier-portal checks for issued documents. No authentication: the
 * reference number printed on the document is what a verifier types in.
 *
 * <p>Verification never trusts the stored {@code file_hash} on its own -- it
 * re-hashes {@code document_data} and compares. Signature verification
 * against {@code org_certificates.public_key} joins this check once
 * documents are signed at issuance.
 */
@ApplicationScoped
public class VerificationService {

    private final DocumentRepository documentRepo;

    private final Logger logger;

    @Inject
    public VerificationService(DocumentRepository documentRepo, Logger logger) {
        this.documentRepo = documentRepo;
        this.logger = logger;
    }

    /**
     * Looks up the issued document for {@code referenceNumber} and checks
     * that its stored bytes still match the hash recorded at issuance.
     * Returns empty when the reference is blank, unknown, or belongs to a
     * request with no issued document (pending or rejected), so a verifier
     * learns nothing about requests that never produced a document.
     */
    @Transactional
    public Optional<DocumentVerificationView> verifyByReference(@Nullable String referenceNumber) {
        logger.tracef("Verifying document by reference %s", referenceNumber);
        if (referenceNumber == null || referenceNumber.isBlank()) {
            return Optional.empty();
        }
        // References are lowercase UUID strings; verifiers may retype them in uppercase.
        final var normalized = referenceNumber.trim().toLowerCase(Locale.ROOT);

        final var document = documentRepo.findByReferenceNumber(normalized).orElse(null);
        if (document == null) {
            logger.debugf("No issued document for reference %s", normalized);
            return Optional.empty();
        }
        final var details = documentRepo.findVerificationDetailsByReferenceNumber(normalized).orElse(null);
        if (details == null) {
            return Optional.empty();
        }

        final var recomputedHash = DocumentHash.sha256Hex(document.getDocumentData());
        if (recomputedHash.equalsIgnoreCase(document.getFileHash())) {
            logger.debugf("Document for reference %s verified intact", normalized);
            return Optional.of(details.setResult(DocumentVerificationView.Result.INTACT));
        }

        logger.warnf("Document for reference %s failed integrity check -- stored file_hash=%s, recomputed=%s",
                normalized, document.getFileHash(), recomputedHash);
        return Optional.of(details.setResult(DocumentVerificationView.Result.TAMPERED));
    }
}
