package com.oppshan.securedoc.dto;

import com.google.common.base.MoreObjects;
import jakarta.annotation.Nullable;

import java.io.Serial;
import java.io.Serializable;
import java.time.Instant;
import java.util.Objects;

/**
 * Result of a verifier-portal check on {@code /verify.xhtml}, returned by
 * {@code VerificationService.verifyByReference}, {@code verifyByToken},
 * {@code verifyByQrImage} and {@code verifyUpload}.
 *
 * <p>Carries only what a verifier needs to compare against the document in
 * hand: document type, issuing office, holder's name, issue time (also
 * the signing time), the approving official and the SHA-256 fingerprint. No address,
 * date of birth, or PDF bytes -- the lookup is unauthenticated. The
 * constructor matches the JPQL projection on
 * {@link com.oppshan.securedoc.repository.DocumentRepository#findVerificationDetailsByDocumentId},
 * so no LONGBLOB is selected to build it; {@link #result},
 * {@link #approverName} and {@link #fileChecked} are set by the service
 * after it checks the bytes and their signature.
 */
public class DocumentVerificationView implements Serializable {

    @Serial
    private static final long serialVersionUID = 4720193846571029384L;

    private String referenceNumber;

    private String documentName;

    private String organizationName;

    private String firstName;

    @Nullable
    private String middleName;

    private String lastName;

    private Instant issuedAt;

    private String fileHash;

    @Nullable
    private Result result;

    // Read from the document's signed leaf; set only when the signature checks out.
    @Nullable
    private String approverName;

    // True when the verifier uploaded the PDF and it is the issued file byte
    // for byte; false for lookups, which only check the stored copy.
    private boolean fileChecked;

    public DocumentVerificationView() {
    }

    public DocumentVerificationView(String referenceNumber,
                                    String documentName,
                                    String organizationName,
                                    String firstName,
                                    @Nullable String middleName,
                                    String lastName,
                                    Instant issuedAt,
                                    String fileHash) {
        this.referenceNumber = referenceNumber;
        this.documentName = documentName;
        this.organizationName = organizationName;
        this.firstName = firstName;
        this.middleName = middleName;
        this.lastName = lastName;
        this.issuedAt = issuedAt;
        this.fileHash = fileHash;
    }

    public String getHolderName() {
        final var builder = new StringBuilder(firstName.trim());
        if (middleName != null && !middleName.isBlank()) {
            builder.append(' ').append(middleName.trim());
        }
        return builder.append(' ').append(lastName.trim()).toString();
    }

    public boolean isValid() {
        return result == Result.VALID;
    }

    public String getReferenceNumber() {
        return referenceNumber;
    }

    public DocumentVerificationView setReferenceNumber(String referenceNumber) {
        this.referenceNumber = referenceNumber;
        return this;
    }

    public String getDocumentName() {
        return documentName;
    }

    public DocumentVerificationView setDocumentName(String documentName) {
        this.documentName = documentName;
        return this;
    }

    public String getOrganizationName() {
        return organizationName;
    }

    public DocumentVerificationView setOrganizationName(String organizationName) {
        this.organizationName = organizationName;
        return this;
    }

    public String getFirstName() {
        return firstName;
    }

    public DocumentVerificationView setFirstName(String firstName) {
        this.firstName = firstName;
        return this;
    }

    @Nullable
    public String getMiddleName() {
        return middleName;
    }

    public DocumentVerificationView setMiddleName(@Nullable String middleName) {
        this.middleName = middleName;
        return this;
    }

    public String getLastName() {
        return lastName;
    }

    public DocumentVerificationView setLastName(String lastName) {
        this.lastName = lastName;
        return this;
    }

    public Instant getIssuedAt() {
        return issuedAt;
    }

    public DocumentVerificationView setIssuedAt(Instant issuedAt) {
        this.issuedAt = issuedAt;
        return this;
    }

    @Nullable
    public String getApproverName() {
        return approverName;
    }

    public DocumentVerificationView setApproverName(@Nullable String approverName) {
        this.approverName = approverName;
        return this;
    }

    public String getFileHash() {
        return fileHash;
    }

    public DocumentVerificationView setFileHash(String fileHash) {
        this.fileHash = fileHash;
        return this;
    }

    @Nullable
    public Result getResult() {
        return result;
    }

    public DocumentVerificationView setResult(@Nullable Result result) {
        this.result = result;
        return this;
    }

    /**
     * Whether the check covered the verifier's own file (an upload) rather
     * than only the copy SecureDoc stored (a QR code or reference lookup).
     */
    public boolean isFileChecked() {
        return fileChecked;
    }

    public DocumentVerificationView setFileChecked(boolean fileChecked) {
        this.fileChecked = fileChecked;
        return this;
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof DocumentVerificationView that)) {
            return false;
        }
        return Objects.equals(referenceNumber, that.referenceNumber) &&
               Objects.equals(documentName, that.documentName) &&
               Objects.equals(organizationName, that.organizationName) &&
               Objects.equals(firstName, that.firstName) &&
               Objects.equals(middleName, that.middleName) &&
               Objects.equals(lastName, that.lastName) &&
               Objects.equals(issuedAt, that.issuedAt) &&
               Objects.equals(fileHash, that.fileHash) &&
               result == that.result &&
               Objects.equals(approverName, that.approverName) &&
               fileChecked == that.fileChecked;
    }

    @Override
    public int hashCode() {
        return Objects.hash(referenceNumber, documentName, organizationName,
                firstName, middleName, lastName, issuedAt, fileHash, result, approverName, fileChecked);
    }

    @Override
    public String toString() {
        return MoreObjects.toStringHelper(this)
                .add("referenceNumber", referenceNumber)
                .add("documentName", documentName)
                .add("organizationName", organizationName)
                .add("issuedAt", issuedAt)
                .add("fileHash", fileHash)
                .add("result", result)
                .add("approverName", approverName)
                .add("fileChecked", fileChecked)
                .toString();
    }

    /**
     * The first check that failed, in the order the service runs them, or
     * {@link #VALID}.
     */
    public enum Result {

        /**
         * Unaltered, signed by this document's leaf, chained to the
         * SecureDoc root and not revoked.
         */
        VALID,

        /**
         * The stored bytes no longer match the {@code file_hash} recorded
         * at issuance.
         */
        TAMPERED,

        /**
         * Unaltered, but issued before signing existed, so there is no
         * signature to check.
         */
        UNSIGNED,

        /**
         * The PDF's signature is missing, malformed, or doesn't verify
         * with this document's leaf.
         */
        INVALID_SIGNATURE,

        /**
         * The leaf isn't this office's, or its chain doesn't reach the
         * SecureDoc root, or a certificate wasn't valid when signed.
         */
        UNTRUSTED,

        /**
         * The document's leaf, or its office's signing certificate, was
         * revoked.
         */
        REVOKED
    }
}
