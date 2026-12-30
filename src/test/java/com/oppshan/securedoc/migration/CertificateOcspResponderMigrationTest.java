package com.oppshan.securedoc.migration;

import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.transaction.Transactional;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.is;

/**
 * What V14 changes in {@code certificate}.
 */
@QuarkusTest
class CertificateOcspResponderMigrationTest {

    private static final String CERT_TYPE_COLUMN = """
            SELECT COLUMN_TYPE, IS_NULLABLE FROM INFORMATION_SCHEMA.COLUMNS
            WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'certificate'
              AND COLUMN_NAME = 'cert_type'
            """;

    private static final String SERIAL_NUMBER_INDEX = """
            SELECT COLUMN_NAME, NON_UNIQUE FROM INFORMATION_SCHEMA.STATISTICS
            WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'certificate'
              AND INDEX_NAME = 'idx_certificate_serial_number'
            ORDER BY SEQ_IN_INDEX
            """;

    @Inject
    EntityManager entityManager;

    @Test
    @Transactional
    void shouldAllowTheOcspResponderType() {
        final var column = (Object[]) entityManager.createNativeQuery(CERT_TYPE_COLUMN).getSingleResult();

        assertThat(column[0], is("enum('ROOT','INTERMEDIATE','LEAF','OCSP_RESPONDER')"));
        assertThat(column[1], is("NO"));
    }

    @Test
    @Transactional
    void shouldIndexTheSerialNumber() {
        final List<?> columns = entityManager.createNativeQuery(SERIAL_NUMBER_INDEX).getResultList();

        assertThat(columns.stream().map(row -> ((Object[]) row)[0] + " unique=" + ((Object[]) row)[1]).toList(),
                contains("serial_number unique=1"));
    }
}
