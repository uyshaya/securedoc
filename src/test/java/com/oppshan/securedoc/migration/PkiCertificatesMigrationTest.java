package com.oppshan.securedoc.migration;

import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.transaction.Transactional;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.is;

/**
 * Constraints that V10 adds to, or removes from, the migrated schema.
 */
@QuarkusTest
class PkiCertificatesMigrationTest {

    private static final String FOREIGN_KEYS_OF_TABLE = """
            SELECT CONSTRAINT_NAME FROM INFORMATION_SCHEMA.REFERENTIAL_CONSTRAINTS
            WHERE CONSTRAINT_SCHEMA = DATABASE() AND TABLE_NAME = :tableName
              AND REFERENCED_TABLE_NAME = :referencedTable
            """;

    private static final String SINGLE_COLUMN_UNIQUE_INDEXES = """
            SELECT unique_index.INDEX_NAME FROM INFORMATION_SCHEMA.STATISTICS unique_index
            WHERE unique_index.TABLE_SCHEMA = DATABASE()
              AND unique_index.TABLE_NAME = :tableName
              AND unique_index.COLUMN_NAME = :columnName
              AND unique_index.NON_UNIQUE = 0
              AND (SELECT COUNT(*) FROM INFORMATION_SCHEMA.STATISTICS index_column
                   WHERE index_column.TABLE_SCHEMA = unique_index.TABLE_SCHEMA
                     AND index_column.TABLE_NAME = unique_index.TABLE_NAME
                     AND index_column.INDEX_NAME = unique_index.INDEX_NAME) = 1
            """;

    private static final String COLUMN_TYPE = """
            SELECT COLUMN_TYPE FROM INFORMATION_SCHEMA.COLUMNS
            WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = :tableName AND COLUMN_NAME = :columnName
            """;

    private static final String COLUMN_NULLABLE = """
            SELECT IS_NULLABLE FROM INFORMATION_SCHEMA.COLUMNS
            WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = :tableName AND COLUMN_NAME = :columnName
            """;

    private static final String COLUMN_COUNT = """
            SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS
            WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = :tableName AND COLUMN_NAME = :columnName
            """;

    private static final String INDEX_COUNT = """
            SELECT COUNT(*) FROM INFORMATION_SCHEMA.STATISTICS
            WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = :tableName AND INDEX_NAME = :indexName
            """;

    private static final String TABLE_COUNT = """
            SELECT COUNT(*) FROM INFORMATION_SCHEMA.TABLES
            WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = :tableName
            """;

    @Inject
    EntityManager entityManager;

    @Test
    @Transactional
    void shouldDropForeignKeysThatCrossThePkiBoundary() {
        assertThat(foreignKeys("certificate", "organization"), is(empty()));
        assertThat(foreignKeys("document", "certificate"), is(empty()));
    }

    @Test
    @Transactional
    void shouldLinkCertificateToItsIssuer() {
        assertThat(foreignKeys("certificate", "certificate"), contains("fk_certificate_issuer"));
    }

    @Test
    @Transactional
    void shouldRenameDocumentCertificateColumnAndDropItsPlainIndex() {
        assertThat(columnCount("document", "org_certificate_id"), is(0L));
        assertThat(columnCount("document", "certificate_id"), is(1L));
        assertThat(indexCount("document", "idx_documents_org_certificate_id"), is(0L));
    }

    @Test
    @Transactional
    void shouldAllowOneDocumentPerLeafAndPerRequest() {
        assertThat(uniqueIndexes("document", "certificate_id"), contains("uc_document_certificate"));
        assertThat(uniqueIndexes("document", "request_id").size(), is(1));
    }

    @Test
    @Transactional
    void shouldStoreValidityAsDatetimeBeyond2038() {
        assertThat(columnType("certificate", "not_before"), is("datetime"));
        assertThat(columnType("certificate", "expiry_date"), is("datetime"));
    }

    @Test
    @Transactional
    void shouldFitDistinguishedNamesWithLongOrganizationNames() {
        assertThat(columnType("certificate", "subject_dn"), is("varchar(1024)"));
        assertThat(columnType("certificate", "issuer_name"), is("varchar(1024)"));
    }

    @Test
    @Transactional
    void shouldLetTheSecureDocRootBelongToNoOrganization() {
        assertThat(isNullable("certificate", "organization_id"), is("YES"));
    }

    @Test
    @Transactional
    void shouldGiveEachPrivateKeyItsOwnSymmetricKey() {
        assertThat(uniqueIndexes("asymmetric_key", "symmetric_key_id"), contains("uc_asymmetric_key_symmetric_key"));
        assertThat(columnCount("symmetric_key", "organization_id"), is(0L));
        assertThat(isNullable("symmetric_key", "encrypted_key"), is("NO"));
        assertThat(isNullable("symmetric_key", "master_key_version"), is("NO"));
    }

    @Test
    @Transactional
    void shouldKeepEachPrivateKeyAlongsideItsCertificateAndSymmetricKey() {
        assertThat(foreignKeys("asymmetric_key", "certificate"), contains("fk_asymmetric_key_certificate"));
        assertThat(foreignKeys("asymmetric_key", "symmetric_key"), contains("fk_asymmetric_key_symmetric_key"));
        assertThat(isNullable("asymmetric_key", "symmetric_key_id"), is("NO"));
        assertThat(isNullable("asymmetric_key", "encrypted_private_key"), is("NO"));
    }

    @Test
    @Transactional
    void shouldRenameOrgCertificateToCertificate() {
        assertThat(tableCount("org_certificate"), is(0L));
        assertThat(tableCount("certificate"), is(1L));
    }

    @SuppressWarnings("unchecked")
    private List<String> foreignKeys(String tableName, String referencedTable) {
        return entityManager.createNativeQuery(FOREIGN_KEYS_OF_TABLE)
                .setParameter("tableName", tableName)
                .setParameter("referencedTable", referencedTable)
                .getResultList();
    }

    @SuppressWarnings("unchecked")
    private List<String> uniqueIndexes(String tableName, String columnName) {
        return entityManager.createNativeQuery(SINGLE_COLUMN_UNIQUE_INDEXES)
                .setParameter("tableName", tableName)
                .setParameter("columnName", columnName)
                .getResultList();
    }

    private String isNullable(String tableName, String columnName) {
        return (String) entityManager.createNativeQuery(COLUMN_NULLABLE)
                .setParameter("tableName", tableName)
                .setParameter("columnName", columnName)
                .getSingleResult();
    }

    private long columnCount(String tableName, String columnName) {
        return ((Number) entityManager.createNativeQuery(COLUMN_COUNT)
                .setParameter("tableName", tableName)
                .setParameter("columnName", columnName)
                .getSingleResult()).longValue();
    }

    private long indexCount(String tableName, String indexName) {
        return ((Number) entityManager.createNativeQuery(INDEX_COUNT)
                .setParameter("tableName", tableName)
                .setParameter("indexName", indexName)
                .getSingleResult()).longValue();
    }

    private long tableCount(String tableName) {
        return ((Number) entityManager.createNativeQuery(TABLE_COUNT)
                .setParameter("tableName", tableName)
                .getSingleResult()).longValue();
    }

    private String columnType(String tableName, String columnName) {
        return (String) entityManager.createNativeQuery(COLUMN_TYPE)
                .setParameter("tableName", tableName)
                .setParameter("columnName", columnName)
                .getSingleResult();
    }
}
