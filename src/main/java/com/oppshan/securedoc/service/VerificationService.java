package com.oppshan.securedoc.service;

import com.oppshan.securedoc.dto.DocumentVerificationView;
import com.oppshan.securedoc.dto.DocumentVerificationView.Result;
import com.oppshan.securedoc.exception.BusinessException;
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

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Locale;
import java.util.Optional;

/**
 * Verifier-portal checks for issued documents. No authentication. A
 * verifier finds the document one of four ways: opening its QR link
 * ({@link #verifyByToken}), uploading a photo of the QR code
 * ({@link #verifyByQrImage}), typing the reference number
 * ({@link #verifyByReference}) or uploading the PDF ({@link #verifyUpload}).
 * The first three are lookups: they check the copy SecureDoc stored, not the
 * copy the verifier holds. The upload checks the verifier's own file.
 *
 * <p>Checks run in order and the first failure is the result:
 * <ol>
 *     <li>re-hash the PDF (the stored {@code document_data}, or the upload)
 *     against the {@code file_hash} recorded at issuance, else
 *     {@code TAMPERED};</li>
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

    private static final byte[] PDF_HEADER = "%PDF-".getBytes(StandardCharsets.US_ASCII);

    // PDF readers accept the header anywhere in the first 1024 bytes.
    private static final int PDF_HEADER_SEARCH_LENGTH = 1024;

    private final DocumentRepository documentRepository;

    private final PdfSignatureReader pdfSignatureReader;

    private final SignatureVerifier signatureVerifier;

    private final QrCodeReader qrCodeReader;

    private final VerificationLinks verificationLinks;

    private final Logger logger;

    @Inject
    public VerificationService(DocumentRepository documentRepository,
                               PdfSignatureReader pdfSignatureReader,
                               SignatureVerifier signatureVerifier,
                               QrCodeReader qrCodeReader,
                               VerificationLinks verificationLinks,
                               Logger logger) {
        this.documentRepository = documentRepository;
        this.pdfSignatureReader = pdfSignatureReader;
        this.signatureVerifier = signatureVerifier;
        this.qrCodeReader = qrCodeReader;
        this.verificationLinks = verificationLinks;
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
        return findByToken(verificationToken);
    }

    /**
     * Reads the QR codes in a photo or screenshot and checks the document
     * the first SecureDoc code names, as {@link #verifyByToken} would.
     * Returns empty when that code's token is unknown.
     *
     * @throws BusinessException {@code verification.qr.unreadable} when the
     *                           bytes aren't a readable JPEG or PNG image,
     *                           {@code verification.qr.not.found} when it
     *                           holds no QR code, and
     *                           {@code verification.qr.not.securedoc} when
     *                           none of its codes is a link to this verifier
     *                           portal
     */
    @Transactional
    public Optional<DocumentVerificationView> verifyByQrImage(@Nullable byte[] imageBytes) {
        logger.tracef("Verifying document by QR code image");
        if (imageBytes == null || imageBytes.length == 0) {
            throw BusinessException.qrImageUnreadable();
        }
        final var qrTexts = qrCodeReader.read(imageBytes);
        if (qrTexts.isEmpty()) {
            throw BusinessException.qrCodeNotFound();
        }
        final var verificationToken = qrTexts.stream()
                .map(verificationLinks::tokenFrom)
                .flatMap(Optional::stream)
                .findFirst()
                .orElseThrow(() -> {
                    logger.debugf("QR code image holds %d codes, none of them SecureDoc's", qrTexts.size());
                    return BusinessException.qrCodeNotSecureDoc();
                });
        return findByToken(verificationToken);
    }

    /**
     * The full proof check: finds the issued document whose
     * {@code file_hash} is the upload's SHA-256 and checks the upload
     * itself. Returns empty when no issued document has exactly these bytes:
     * SecureDoc didn't issue the file, or it changed after issuance. The
     * file is never stored or logged.
     *
     * @throws BusinessException {@code verification.upload.not.pdf} when
     *                           the bytes have no PDF header
     */
    @Transactional
    public Optional<DocumentVerificationView> verifyUpload(@Nullable byte[] pdfBytes) {
        logger.tracef("Verifying uploaded PDF");
        if (!looksLikePdf(pdfBytes)) {
            throw BusinessException.uploadNotPdf();
        }
        final var fileHash = DocumentHash.sha256Hex(pdfBytes);
        final var matches = documentRepository.findByFileHash(fileHash);
        if (matches.isEmpty()) {
            logger.debugf("No issued document has fingerprint %s", fileHash);
            return Optional.empty();
        }
        if (matches.size() > 1) {
            logger.warnf("%d documents share fingerprint %s; checking the earliest", matches.size(), fileHash);
        }
        return verify(matches.getFirst(), pdfBytes)
                .map(view -> view.setFileChecked(true));
    }

    private Optional<DocumentVerificationView> findByToken(String verificationToken) {
        return documentRepository.findByVerificationToken(verificationToken.trim()).flatMap(this::verify);
    }

    private static boolean looksLikePdf(@Nullable byte[] bytes) {
        if (bytes == null) {
            return false;
        }
        final var searchEnd = Math.min(bytes.length, PDF_HEADER_SEARCH_LENGTH) - PDF_HEADER.length;
        for (int offset = 0; offset <= searchEnd; offset++) {
            if (Arrays.equals(bytes, offset, offset + PDF_HEADER.length, PDF_HEADER, 0, PDF_HEADER.length)) {
                return true;
            }
        }
        return false;
    }

    private Optional<DocumentVerificationView> verify(Document document) {
        return verify(document, document.getDocumentData());
    }

    /**
     * Checks {@code pdfBytes} as the given document: its stored copy for a
     * lookup, the verifier's file for an upload.
     */
    private Optional<DocumentVerificationView> verify(Document document, byte[] pdfBytes) {
        return documentRepository.findVerificationDetailsByDocumentId(document.getId())
                .map(details -> withResult(details, document, pdfBytes));
    }

    private DocumentVerificationView withResult(DocumentVerificationView details, Document document,
                                                byte[] pdfBytes) {
        if (!hashMatches(document, pdfBytes)) {
            return details.setResult(Result.TAMPERED);
        }
        if (document.getCertificateId() == null) {
            logger.debugf("Document %s predates signing", document.getId());
            return details.setResult(Result.UNSIGNED);
        }
        final var outcome = checkSignature(document, pdfBytes);
        logger.debugf("Document %s verified: %s", document.getId(), outcome.status());
        return details.setResult(resultFor(outcome.status())).setApproverName(outcome.approverName());
    }

    private boolean hashMatches(Document document, byte[] pdfBytes) {
        final var recomputedHash = DocumentHash.sha256Hex(pdfBytes);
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
    private VerificationOutcome checkSignature(Document document, byte[] pdfBytes) {
        final var embeddedSignature = pdfSignatureReader.read(pdfBytes).orElse(null);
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
