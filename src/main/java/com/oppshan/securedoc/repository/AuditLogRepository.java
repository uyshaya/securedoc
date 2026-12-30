package com.oppshan.securedoc.repository;

import com.oppshan.securedoc.common.StatefulWriteRepository;
import com.oppshan.securedoc.model.AuditLog;
import jakarta.data.repository.CrudRepository;
import jakarta.data.repository.Query;
import jakarta.data.repository.Repository;

import java.util.List;
import java.util.UUID;

/**
 * Append-only: entries go in through {@code insertWithSession} and are
 * never updated or deleted.
 */
@Repository
public interface AuditLogRepository extends CrudRepository<AuditLog, UUID>, StatefulWriteRepository<AuditLog> {

    // Hits idx_audit_log_organization_created.
    @Query("""
            FROM AuditLog
            WHERE organizationId = :organizationId
              AND action = :action
            ORDER BY createdAt DESC
            """)
    List<AuditLog> listByOrganizationIdAndAction(UUID organizationId, String action);
}
