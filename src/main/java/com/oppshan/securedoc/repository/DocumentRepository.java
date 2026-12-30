package com.oppshan.securedoc.repository;

import com.oppshan.securedoc.common.StatefulWriteRepository;
import com.oppshan.securedoc.dto.DocumentVerificationView;
import com.oppshan.securedoc.dto.RevocableDocumentView;
import com.oppshan.securedoc.model.Document;
import jakarta.data.repository.CrudRepository;
import jakarta.data.repository.Query;
import jakarta.data.repository.Repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface DocumentRepository
        extends CrudRepository<Document, UUID>, StatefulWriteRepository<Document> {

    // Tenant-scoped load: a staff member can only see documents for requests
    // in their own organization. Hits idx_document_request_id then the
    // unique constraint on request_id keeps the join collapse cheap.
    @Query("""
            FROM Document d
            WHERE d.request.id = :requestId
              AND d.request.organization.id = :organizationId
            """)
    Optional<Document> findByRequestIdAndOrganizationId(UUID requestId, UUID organizationId);

    // Existence probe for idempotent issuance -- approve clicked twice must
    // not insert a duplicate (the UNIQUE constraint on request_id would also
    // catch it, but checking first avoids surfacing a constraint violation).
    @Query("""
            SELECT COUNT(d)
            FROM Document d
            WHERE d.request.id = :requestId
            """)
    long countByRequestId(UUID requestId);

    // Verifier-portal load of the issued document for a request reference,
    // so the service can re-hash document_data. Only the document row is
    // read -- the request association stays an unloaded proxy. Requests
    // without an issued document (pending, rejected) return empty. Hits
    // uc_request_reference_number then uc_document_request.
    @Query("""
            FROM Document d
            WHERE d.request.referenceNumber = :referenceNumber
            """)
    Optional<Document> findByReferenceNumber(String referenceNumber);

    // Verifier-portal load by the token in the document's QR code. Hits the
    // unique index on verification_token.
    @Query("""
            FROM Document d
            WHERE d.verificationToken = :verificationToken
            """)
    Optional<Document> findByVerificationToken(String verificationToken);

    // Verifier-portal full proof check: the documents whose stored PDF has
    // this SHA-256 fingerprint. Hits idx_document_file_hash. A list, not an
    // Optional: the index isn't unique, and two rows with the same bytes
    // would otherwise throw instead of verifying.
    @Query("""
            FROM Document d
            WHERE d.fileHash = :fileHash
            ORDER BY d.issuedAt
            """)
    List<Document> findByFileHash(String fileHash);

    // Display fields for the verifier result, as scalar columns only -- a
    // fetch join would drag in the template's .docx and the requester's ID
    // image (both eager LONGBLOBs) just to read two names.
    @Query("""
            SELECT new com.oppshan.securedoc.dto.DocumentVerificationView(
                r.referenceNumber, t.name, o.name,
                rq.firstName, rq.middleName, rq.lastName,
                d.issuedAt, d.fileHash)
            FROM Document d
            JOIN d.request r
            JOIN r.template t
            JOIN r.organization o
            JOIN r.requester rq
            WHERE d.id = :documentId
            """)
    Optional<DocumentVerificationView> findVerificationDetailsByDocumentId(UUID documentId);

    // The owner's "Revoke a document" search: one document of this
    // organization by reference, as scalar columns (see above). Another
    // organization's document is empty, like an unknown reference.
    @Query("""
            SELECT new com.oppshan.securedoc.dto.RevocableDocumentView(
                r.referenceNumber, t.name,
                rq.firstName, rq.middleName, rq.lastName,
                d.issuedAt, d.certificateId)
            FROM Document d
            JOIN d.request r
            JOIN r.template t
            JOIN r.requester rq
            WHERE r.referenceNumber = :referenceNumber
              AND r.organization.id = :organizationId
            """)
    Optional<RevocableDocumentView> findRevocableByReferenceNumberAndOrganizationId(String referenceNumber,
                                                                                   UUID organizationId);

    // The issuing organization, which the document's leaf must belong to.
    @Query("""
            SELECT r.organization.id
            FROM Document d
            JOIN d.request r
            WHERE d.id = :documentId
            """)
    Optional<UUID> findOrganizationIdByDocumentId(UUID documentId);
}
