package com.oppshan.securedoc.service;

import com.oppshan.securedoc.dto.AuditLogCreate;
import com.oppshan.securedoc.model.AuditLog;
import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.nullValue;

/**
 * {@link AuditLogService} against MySQL: the entity maps {@code audit_log}
 * as migrated, and an entry commits on its own.
 */
@QuarkusTest
class AuditLogServiceTest {

    @Inject
    AuditLogService auditLogService;

    @Inject
    EntityManager entityManager;

    @Test
    void record_writesEveryFieldStampedNow() {
        final var organizationId = UUID.randomUUID();
        final var entityId = UUID.randomUUID();
        final var before = Instant.now().truncatedTo(ChronoUnit.SECONDS);

        auditLogService.record(new AuditLogCreate()
                .setOrganizationId(organizationId)
                .setActorRole(AuditLog.ActorRole.SYSTEM)
                .setAction(AuditLog.ACTION_CERTIFICATE_REVOKED)
                .setEntityType(AuditLog.ENTITY_TYPE_CERTIFICATE)
                .setEntityId(entityId)
                .setDetails("reason=KEY_COMPROMISE")
                .setIpAddress("2001:db8::1"));

        final var stored = storedEntryFor(entityId);
        assertThat(stored.getOrganizationId(), is(organizationId));
        assertThat(stored.getActorId(), is(nullValue()));
        assertThat(stored.getActorRole(), is(AuditLog.ActorRole.SYSTEM));
        assertThat(stored.getAction(), is(AuditLog.ACTION_CERTIFICATE_REVOKED));
        assertThat(stored.getEntityType(), is(AuditLog.ENTITY_TYPE_CERTIFICATE));
        assertThat(stored.getDetails(), is("reason=KEY_COMPROMISE"));
        assertThat(stored.getIpAddress(), is("2001:db8::1"));
        assertThat(stored.getCreatedAt(), is(greaterThanOrEqualTo(before)));
    }

    @Test
    void record_keepsADetailsTextOfFiveHundredCharacters() {
        final var entityId = UUID.randomUUID();

        auditLogService.record(new AuditLogCreate()
                .setAction(AuditLog.ACTION_CERTIFICATE_REVOKED)
                .setEntityId(entityId)
                .setDetails("d".repeat(500)));

        assertThat(storedEntryFor(entityId).getDetails().length(), is(500));
    }

    private AuditLog storedEntryFor(UUID entityId) {
        return QuarkusTransaction.requiringNew().call(() -> entityManager
                .createQuery("FROM AuditLog WHERE entityId = :entityId", AuditLog.class)
                .setParameter("entityId", entityId)
                .getSingleResult());
    }
}
