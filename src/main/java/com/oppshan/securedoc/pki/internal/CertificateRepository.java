package com.oppshan.securedoc.pki.internal;

import com.oppshan.securedoc.pki.api.CertificateType;
import com.oppshan.securedoc.pki.api.RevocationReason;
import jakarta.annotation.Nullable;
import jakarta.data.repository.CrudRepository;
import jakarta.data.repository.Query;
import jakarta.data.repository.Repository;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Writes go through {@link CrudRepository#insert}. The app's
 * {@code StatefulWriteRepository} mix-in is not used, because the pki
 * module may not depend on app packages.
 */
@Repository
public interface CertificateRepository extends CrudRepository<Certificate, UUID> {

    // Hits idx_certificate_organization_type_active.
    @Query("""
            FROM Certificate
            WHERE organizationId = :organizationId
              AND certificateType = :certificateType
              AND active = true
              AND revokedAt IS NULL
            ORDER BY notBefore DESC
            """)
    List<Certificate> listActiveByOrganizationIdAndType(UUID organizationId, CertificateType certificateType);

    // The SecureDoc root has no organization, so it can't go through the
    // organization query above.
    @Query("""
            FROM Certificate
            WHERE certificateType = :certificateType
              AND active = true
              AND revokedAt IS NULL
            ORDER BY notBefore DESC
            """)
    List<Certificate> listActiveByType(CertificateType certificateType);

    // Hits idx_certificate_organization_type_active on its first column.
    @Query("""
            FROM Certificate
            WHERE organizationId = :organizationId
              AND revokedAt IS NOT NULL
            ORDER BY revokedAt DESC
            """)
    List<Certificate> listRevokedByOrganizationId(UUID organizationId);

    // All of an organization's certificates of one tier, newest first.
    @Query("""
            FROM Certificate
            WHERE organizationId = :organizationId
              AND certificateType = :certificateType
            ORDER BY notBefore DESC
            """)
    List<Certificate> listByOrganizationIdAndType(UUID organizationId, CertificateType certificateType);

    // Active, unrevoked certificates of one tier that are valid at :now and
    // expire by :dueBy, soonest first.
    @Query("""
            FROM Certificate
            WHERE certificateType = :certificateType
              AND active = true
              AND revokedAt IS NULL
              AND notBefore <= :now
              AND notAfter >= :now
              AND notAfter <= :dueBy
            ORDER BY notAfter
            """)
    List<Certificate> listDueForRenewal(CertificateType certificateType, Instant now, Instant dueBy);

    // Certificates of one tier that expired before :now and still have a
    // stored private key.
    @Query("""
            SELECT certificate
            FROM Certificate certificate
            WHERE certificate.certificateType = :certificateType
              AND certificate.notAfter < :now
              AND EXISTS (
                  SELECT 1
                  FROM AsymmetricKey asymmetricKey
                  WHERE asymmetricKey.certificateId = certificate.id
              )
            ORDER BY certificate.notAfter
            """)
    List<Certificate> listExpiredWithStoredKey(CertificateType certificateType, Instant now);

    // Certificates of one type valid at :now, whatever their state: active,
    // retired or revoked. Soonest to expire first.
    @Query("""
            FROM Certificate
            WHERE certificateType = :certificateType
              AND notBefore <= :now
              AND notAfter >= :now
            ORDER BY notAfter, id
            """)
    List<Certificate> listValidAt(CertificateType certificateType, Instant now);

    // Certificates of one type a CA issued, latest expiry first.
    @Query("""
            FROM Certificate
            WHERE issuerCertificateId = :issuerCertificateId
              AND certificateType = :certificateType
            ORDER BY notAfter DESC, id
            """)
    List<Certificate> listByIssuerCertificateIdAndType(UUID issuerCertificateId, CertificateType certificateType);

    // Certificates with this serial number (lower-case hex). Serials are 159
    // random bits, so there is normally one; the caller checks the issuer.
    @Query("""
            FROM Certificate
            WHERE serialNumber = :serialNumber
            ORDER BY id
            """)
    List<Certificate> listBySerialNumber(String serialNumber);

    // Revoked certificates a CA issued, in revocation order: its revocation
    // list's entries.
    @Query("""
            FROM Certificate
            WHERE issuerCertificateId = :issuerCertificateId
              AND revokedAt IS NOT NULL
            ORDER BY revokedAt, id
            """)
    List<Certificate> listRevokedByIssuerCertificateId(UUID issuerCertificateId);

    // Guarded like revoke: of two renewals racing for one certificate only
    // one retires it; the other gets 0 and renews nothing.
    @Query("""
            UPDATE Certificate
            SET active = false,
                retiredAt = :retiredAt
            WHERE id = :id
              AND active = true
              AND revokedAt IS NULL
            """)
    int retire(UUID id, Instant retiredAt);

    // Guarded by revokedAt IS NULL, so of two revocations racing only one
    // changes the row; the other gets 0 and is refused.
    @Query("""
            UPDATE Certificate
            SET revokedAt = :revokedAt,
                revocationReason = :revocationReason,
                compromisedAt = :compromisedAt
            WHERE id = :id
              AND revokedAt IS NULL
            """)
    int revoke(UUID id, Instant revokedAt, RevocationReason revocationReason, @Nullable Instant compromisedAt);
}
