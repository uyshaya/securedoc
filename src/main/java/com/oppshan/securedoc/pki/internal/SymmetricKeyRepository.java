package com.oppshan.securedoc.pki.internal;

import jakarta.data.repository.CrudRepository;
import jakarta.data.repository.Query;
import jakarta.data.repository.Repository;

import java.util.UUID;

/**
 * {@link SymmetricKey} rows, found through the {@link AsymmetricKey} that
 * names them. Writes go through {@link CrudRepository#insert}, as in
 * {@link CertificateRepository}.
 */
@Repository
public interface SymmetricKeyRepository extends CrudRepository<SymmetricKey, UUID> {

    @Query("DELETE FROM SymmetricKey WHERE id = :id")
    int deleteKey(UUID id);
}
