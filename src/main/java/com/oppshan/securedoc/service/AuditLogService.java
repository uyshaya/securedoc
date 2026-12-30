package com.oppshan.securedoc.service;

import com.oppshan.securedoc.dto.AuditLogCreate;
import com.oppshan.securedoc.model.AuditLog;
import com.oppshan.securedoc.repository.AuditLogRepository;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;
import org.jboss.logging.Logger;

import java.time.Instant;

/**
 * Writes the audit trail. Each entry commits in its own transaction, so it
 * is written as soon as the action it records has happened, and a failure
 * to write it reaches the caller here rather than at the end of the
 * caller's transaction.
 */
@ApplicationScoped
public class AuditLogService {

    private final AuditLogRepository auditLogRepository;
    private final Logger logger;

    @Inject
    public AuditLogService(AuditLogRepository auditLogRepository, Logger logger) {
        this.auditLogRepository = auditLogRepository;
        this.logger = logger;
    }

    /**
     * Appends one entry, stamped now.
     */
    @Transactional(Transactional.TxType.REQUIRES_NEW)
    public void record(AuditLogCreate auditLogCreate) {
        final var auditLog = auditLogRepository.insertWithSession(AuditLog.recorded(auditLogCreate, Instant.now()));
        auditLogRepository.flushWithSession();
        logger.debugf("Recorded %s on %s %s in organization %s", auditLog.getAction(), auditLog.getEntityType(),
                auditLog.getEntityId(), auditLog.getOrganizationId());
    }
}
