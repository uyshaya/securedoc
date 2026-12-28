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
 * The index V11 adds for the verifier portal's full proof check.
 */
@QuarkusTest
class DocumentFileHashIndexMigrationTest {

    private static final String INDEX_COLUMNS = """
            SELECT COLUMN_NAME, NON_UNIQUE FROM INFORMATION_SCHEMA.STATISTICS
            WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'document'
              AND INDEX_NAME = 'idx_document_file_hash'
            ORDER BY SEQ_IN_INDEX
            """;

    @Inject
    EntityManager entityManager;

    @Test
    @Transactional
    void shouldIndexDocumentsByFileHashWithoutRequiringUniqueness() {
        final List<?> indexColumns = entityManager.createNativeQuery(INDEX_COLUMNS).getResultList();

        assertThat(indexColumns.stream().map(DocumentFileHashIndexMigrationTest::describe).toList(),
                contains("file_hash non-unique"));
    }

    private static String describe(Object row) {
        final var columns = (Object[]) row;
        final var nonUnique = ((Number) columns[1]).intValue() == 1;
        return columns[0] + (nonUnique ? " non-unique" : " unique");
    }
}
