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
