package com.oppshan.securedoc.pki.internal;

import jakarta.data.repository.CrudRepository;
import jakarta.data.repository.Query;
import jakarta.data.repository.Repository;

import java.util.UUID;

/**
 * {@link AsymmetricKey} rows, keyed by certificate id. Writes go through
 * {@link CrudRepository#insert}, as in {@link CertificateRepository}.
 */
@Repository
public interface AsymmetricKeyRepository extends CrudRepository<AsymmetricKey, UUID> {

    @Query("DELETE FROM AsymmetricKey WHERE certificateId = :certificateId")
    int deleteByCertificateId(UUID certificateId);
}
