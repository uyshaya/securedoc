package com.oppshan.securedoc.migration;

import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.transaction.Transactional;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.contains;

/**
 * The column V13 adds to {@code certificate}.
 */
@QuarkusTest
class CertificateRetiredAtMigrationTest {

    private static final String RETIRED_AT_COLUMN = """
            SELECT COLUMN_NAME, COLUMN_TYPE, IS_NULLABLE FROM INFORMATION_SCHEMA.COLUMNS
            WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'certificate'
              AND COLUMN_NAME = 'retired_at'
            """;

    @Inject
    EntityManager entityManager;

    @Test
    @Transactional
    void shouldAddAnOptionalRetiredAtDatetime() {
        final List<?> columns = entityManager.createNativeQuery(RETIRED_AT_COLUMN).getResultList();

        assertThat(columns.stream().map(CertificateRetiredAtMigrationTest::describe).toList(),
                contains("retired_at datetime YES"));
    }

    private static String describe(Object row) {
        final var columns = (Object[]) row;
        return columns[0] + " " + columns[1] + " " + columns[2];
    }
}
