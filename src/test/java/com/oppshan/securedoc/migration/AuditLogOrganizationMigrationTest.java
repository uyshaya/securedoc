package com.oppshan.securedoc.migration;

import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.transaction.Transactional;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.containsInAnyOrder;

/**
 * The columns and index V12 adds to {@code audit_log}.
 */
@QuarkusTest
class AuditLogOrganizationMigrationTest {

    private static final String NEW_COLUMNS = """
            SELECT COLUMN_NAME, COLUMN_TYPE, IS_NULLABLE FROM INFORMATION_SCHEMA.COLUMNS
            WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'audit_log'
              AND COLUMN_NAME IN ('organization_id', 'details')
            """;

    private static final String INDEX_COLUMNS = """
            SELECT COLUMN_NAME FROM INFORMATION_SCHEMA.STATISTICS
            WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'audit_log'
              AND INDEX_NAME = 'idx_audit_log_organization_created'
            ORDER BY SEQ_IN_INDEX
            """;

    @Inject
    EntityManager entityManager;

    @Test
    @Transactional
    void shouldAddOptionalOrganizationAndDetailsColumns() {
        final List<?> columns = entityManager.createNativeQuery(NEW_COLUMNS).getResultList();

        assertThat(columns.stream().map(AuditLogOrganizationMigrationTest::describe).toList(),
                containsInAnyOrder("organization_id char(36) YES", "details varchar(500) YES"));
    }

    @Test
    @Transactional
    void shouldIndexEntriesByOrganizationThenTime() {
        final List<?> indexColumns = entityManager.createNativeQuery(INDEX_COLUMNS).getResultList();

        assertThat(indexColumns, contains("organization_id", "created_at"));
    }

    private static String describe(Object row) {
        final var columns = (Object[]) row;
        return columns[0] + " " + columns[1] + " " + columns[2];
    }
}
