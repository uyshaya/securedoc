package com.oppshan.securedoc.pki.internal;

import com.oppshan.securedoc.pki.api.CertificateType;
import jakarta.data.repository.CrudRepository;
import jakarta.data.repository.Query;
import jakarta.data.repository.Repository;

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
}
