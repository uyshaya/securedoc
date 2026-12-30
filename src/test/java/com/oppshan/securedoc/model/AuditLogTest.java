package com.oppshan.securedoc.model;

import com.oppshan.securedoc.dto.AuditLogCreate;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.UUID;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;

class AuditLogTest {

    @Test
    void actorRole_matchesEachStaffRole() {
        assertThat(AuditLog.ActorRole.of(Staff.Role.STAFF), is(AuditLog.ActorRole.STAFF));
        assertThat(AuditLog.ActorRole.of(Staff.Role.ADMIN), is(AuditLog.ActorRole.ADMIN));
        assertThat(AuditLog.ActorRole.of(Staff.Role.OWNER), is(AuditLog.ActorRole.OWNER));
    }

    @Test
    void recorded_copiesTheInputAndStampsTheTime() {
        final var auditLogCreate = new AuditLogCreate()
                .setOrganizationId(UUID.randomUUID())
                .setActorId(UUID.randomUUID())
                .setActorRole(AuditLog.ActorRole.OWNER)
                .setAction(AuditLog.ACTION_CERTIFICATE_REVOKED)
                .setEntityType(AuditLog.ENTITY_TYPE_CERTIFICATE)
                .setEntityId(UUID.randomUUID())
                .setDetails("reason=PRIVILEGE_WITHDRAWN")
                .setIpAddress("203.0.113.7");
        final var createdAt = Instant.parse("2026-12-28T04:00:00Z");

        final var auditLog = AuditLog.recorded(auditLogCreate, createdAt);

        assertThat(auditLog.getOrganizationId(), is(auditLogCreate.getOrganizationId()));
        assertThat(auditLog.getActorId(), is(auditLogCreate.getActorId()));
        assertThat(auditLog.getActorRole(), is(AuditLog.ActorRole.OWNER));
        assertThat(auditLog.getAction(), is(AuditLog.ACTION_CERTIFICATE_REVOKED));
        assertThat(auditLog.getEntityType(), is(AuditLog.ENTITY_TYPE_CERTIFICATE));
        assertThat(auditLog.getEntityId(), is(auditLogCreate.getEntityId()));
        assertThat(auditLog.getDetails(), is("reason=PRIVILEGE_WITHDRAWN"));
        assertThat(auditLog.getIpAddress(), is("203.0.113.7"));
        assertThat(auditLog.getCreatedAt(), is(createdAt));
    }
}
