package com.oppshan.securedoc.migration;

import com.oppshan.securedoc.model.Organization;
import com.oppshan.securedoc.model.Staff;
import io.quarkus.test.TestTransaction;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;

/**
 * Runs the owner-promotion statement from {@code V9__owner_role.sql} against
 * seeded organizations. Flyway already ran V9 at boot on an empty schema, so
 * this re-executes the same SQL text to check which admin it picks. The test
 * transaction rolls back, so the statement's effect on rows other tests
 * committed is discarded too.
 */
@QuarkusTest
class OwnerRolePromotionMigrationTest {

    private static final String V9_MIGRATION = "db/migration/mysql/V9__owner_role.sql";
    private static final String PROMOTION_STATEMENT_START = "UPDATE staff promoted";

    @Inject
    EntityManager entityManager;

    @Test
    @TestTransaction
    void shouldPromoteEarliestActiveAdminOfEachOrganizationWithoutOwner() throws IOException {
        final var baseTime = Instant.now().truncatedTo(ChronoUnit.SECONDS).minus(30, ChronoUnit.DAYS);

        final var organizationWithAdmins = persistOrganization("V9-ADM-");
        final var inactiveFounder = persistStaff(organizationWithAdmins, Staff.Role.ADMIN, false, baseTime);
        final var earliestActiveAdmin = persistStaff(organizationWithAdmins, Staff.Role.ADMIN, true,
                baseTime.plus(1, ChronoUnit.DAYS));
        final var laterAdmin = persistStaff(organizationWithAdmins, Staff.Role.ADMIN, true,
                baseTime.plus(2, ChronoUnit.DAYS));
        final var olderStaffMember = persistStaff(organizationWithAdmins, Staff.Role.STAFF, true,
                baseTime.minus(1, ChronoUnit.DAYS));

        final var organizationWithOwner = persistOrganization("V9-OWN-");
        final var existingOwner = persistStaff(organizationWithOwner, Staff.Role.OWNER, true,
                baseTime.plus(5, ChronoUnit.DAYS));
        final var olderAdminUnderOwner = persistStaff(organizationWithOwner, Staff.Role.ADMIN, true, baseTime);

        final var organizationWithoutAdmins = persistOrganization("V9-STF-");
        final var onlyStaffMember = persistStaff(organizationWithoutAdmins, Staff.Role.STAFF, true, baseTime);

        runPromotionStatement();

        assertThat(storedRole(earliestActiveAdmin), is("OWNER"));
        assertThat(storedRole(laterAdmin), is("ADMIN"));
        assertThat(storedRole(inactiveFounder), is("ADMIN"));
        assertThat(storedRole(olderStaffMember), is("STAFF"));

        assertThat(storedRole(existingOwner), is("OWNER"));
        assertThat(storedRole(olderAdminUnderOwner), is("ADMIN"));

        assertThat(storedRole(onlyStaffMember), is("STAFF"));
    }

    private void runPromotionStatement() throws IOException {
        entityManager.flush();
        entityManager.createNativeQuery(readPromotionStatement()).executeUpdate();
        entityManager.clear();
    }

    private static String readPromotionStatement() throws IOException {
        try (final var migration = OwnerRolePromotionMigrationTest.class.getClassLoader()
                .getResourceAsStream(V9_MIGRATION)) {
            if (migration == null) {
                throw new IllegalStateException("Classpath resource " + V9_MIGRATION + " is missing");
            }
            final var script = new String(migration.readAllBytes(), StandardCharsets.UTF_8);
            final var start = script.indexOf(PROMOTION_STATEMENT_START);
            if (start < 0) {
                throw new IllegalStateException("No owner promotion statement in " + V9_MIGRATION);
            }
            return script.substring(start, script.indexOf(';', start));
        }
    }

    private Organization persistOrganization(String codePrefix) {
        final var organization = new Organization()
                .setType(Organization.Type.BARANGAY)
                .setName("Owner Promotion Barangay " + codePrefix)
                .setCode(codePrefix + System.nanoTime())
                .setActive(true);
        entityManager.persist(organization);
        return organization;
    }

    /**
     * Persists a staff row, then backdates {@code created_at} with SQL, since
     * the entity listener stamps it with the current time on persist.
     */
    private Staff persistStaff(Organization organization, Staff.Role role, boolean active, Instant createdAt) {
        final var staff = new Staff()
                .setOrganization(organization)
                .setFirstName("Promotion")
                .setLastName(role.name())
                .setEmail("promotion+" + System.nanoTime() + "@example.test")
                .setPasswordHash("$2a$10$placeholderhashvaluefortestsxxxxxxxxxxxxxxxxxxxxxxx")
                .setRole(role)
                .setActive(active);
        entityManager.persist(staff);
        entityManager.flush();
        entityManager.createNativeQuery("UPDATE staff SET created_at = :createdAt WHERE id = :staffId")
                .setParameter("createdAt", createdAt)
                .setParameter("staffId", staff.getId().toString())
                .executeUpdate();
        return staff;
    }

    private String storedRole(Staff staff) {
        return (String) entityManager.createNativeQuery("SELECT role FROM staff WHERE id = :staffId")
                .setParameter("staffId", staff.getId().toString())
                .getSingleResult();
    }
}
