package com.oppshan.securedoc.dto;

import com.google.common.base.MoreObjects;
import jakarta.annotation.Nullable;

import java.io.Serial;
import java.io.Serializable;
import java.time.Instant;
import java.util.Objects;

/**
 * Result of a verifier-portal check on {@code /verify.xhtml}, returned by
 * {@code VerificationService.verifyByReference}.
 *
 * <p>Carries only what a verifier needs to compare against the document in
 * hand: document type, issuing office, holder's name, issue date, and the
 * SHA-256 fingerprint. No address, date of birth, or PDF bytes -- the lookup
 * is unauthenticated. The constructor matches the JPQL projection on
 * {@link com.oppshan.securedoc.repository.DocumentRepository#findVerificationDetailsByReferenceNumber},
 * so no LONGBLOB is selected to build it; {@link #result} is set by the
 * service after it re-hashes the stored bytes.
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

    public boolean isIntact() {
        return result == Result.INTACT;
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
               result == that.result;
    }

    @Override
    public int hashCode() {
        return Objects.hash(referenceNumber, documentName, organizationName,
                firstName, middleName, lastName, issuedAt, fileHash, result);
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
                .toString();
    }

    /**
     * Outcome of re-hashing the stored {@code document_data} and comparing
     * it to the {@code file_hash} recorded at issuance. Signature checking
     * adds to this once documents are signed.
     */
    public enum Result {
        INTACT,
        TAMPERED
    }
}
