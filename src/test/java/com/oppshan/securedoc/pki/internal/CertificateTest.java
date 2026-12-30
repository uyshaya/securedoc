package com.oppshan.securedoc.pki.internal;

import com.oppshan.securedoc.pki.api.CertificateStatus;
import com.oppshan.securedoc.pki.api.CertificateType;
import com.oppshan.securedoc.pki.api.Revocation;
import com.oppshan.securedoc.pki.api.RevocationReason;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.security.cert.X509Certificate;
import java.time.Instant;
import java.util.UUID;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.nullValue;
import static org.hamcrest.Matchers.startsWith;

class CertificateTest {

    private static final Instant NOT_BEFORE = Instant.parse("2026-01-01T00:00:00Z");
    private static final Instant NOT_AFTER = Instant.parse("2031-01-01T00:00:00Z");
    private static final Instant CREATED_AT = Instant.parse("2026-01-01T00:00:05Z");

    private final CertificateAuthority certificateAuthority = new CertificateAuthority();

    private UUID organizationId;
    private UUID issuerId;
    private X509Certificate certificate;
    private Certificate orgCertificate;

    @BeforeEach
    void setUp() {
        organizationId = UUID.randomUUID();
        issuerId = UUID.randomUUID();
        certificate = certificateAuthority.issueRoot(certificateAuthority.generateKeyPair(),
                SubjectNames.intermediate("Barangay Mapping", 2026), NOT_BEFORE, NOT_AFTER);
        orgCertificate = Certificate.issued(organizationId, CertificateType.INTERMEDIATE, certificate,
                issuerId, CREATED_AT);
    }

    @Test
    void shouldCopyCertificateDetailsIntoNewActiveRow() {
        assertThat(orgCertificate.getOrganizationId(), is(organizationId));
        assertThat(orgCertificate.getCertificateType(), is(CertificateType.INTERMEDIATE));
        assertThat(orgCertificate.getIssuerCertificateId(), is(issuerId));
        assertThat(orgCertificate.getSubjectDn(), is("CN=Barangay Mapping Issuing CA 2026,O=Barangay Mapping,C=PH"));
        assertThat(orgCertificate.getIssuerName(), is(certificate.getIssuerX500Principal().getName()));
        assertThat(orgCertificate.getSerialNumber(), is(certificate.getSerialNumber().toString(16)));
        assertThat(orgCertificate.getCertificatePem(), startsWith("-----BEGIN CERTIFICATE-----"));
        assertThat(orgCertificate.getPublicKeyPem(), startsWith("-----BEGIN PUBLIC KEY-----"));
        assertThat(orgCertificate.getNotBefore(), is(NOT_BEFORE));
        assertThat(orgCertificate.getNotAfter(), is(NOT_AFTER));
        assertThat(orgCertificate.isActive(), is(true));
        assertThat(orgCertificate.getRevokedAt(), is(nullValue()));
        assertThat(orgCertificate.getCreatedAt(), is(CREATED_AT));
    }

    @Test
    void shouldBeNotYetValidJustBeforeNotBefore() {
        assertThat(orgCertificate.statusAt(NOT_BEFORE.minusSeconds(1)), is(CertificateStatus.NOT_YET_VALID));
    }

    @Test
    void shouldBeValidFromNotBeforeUntilNotAfterInclusive() {
        assertThat(orgCertificate.statusAt(NOT_BEFORE), is(CertificateStatus.VALID));
        assertThat(orgCertificate.statusAt(NOT_AFTER), is(CertificateStatus.VALID));
    }

    @Test
    void shouldBeExpiredJustAfterNotAfter() {
        assertThat(orgCertificate.statusAt(NOT_AFTER.plusSeconds(1)), is(CertificateStatus.EXPIRED));
    }

    @Test
    void shouldReportRevokedEvenInsideValidityWindow() {
        orgCertificate.setRevokedAt(NOT_BEFORE.plusSeconds(60));

        assertThat(orgCertificate.statusAt(NOT_BEFORE.plusSeconds(120)), is(CertificateStatus.REVOKED));
    }

    @Test
    void shouldSummarizeWithStatusAtGivenMoment() {
        final var certificateId = UUID.randomUUID();
        orgCertificate.setId(certificateId);

        final var summary = orgCertificate.toSummary(NOT_AFTER.plusSeconds(1));

        assertThat(summary.id(), is(certificateId));
        assertThat(summary.type(), is(CertificateType.INTERMEDIATE));
        assertThat(summary.subject(), is(orgCertificate.getSubjectDn()));
        assertThat(summary.serialNumber(), is(orgCertificate.getSerialNumber()));
        assertThat(summary.notBefore(), is(NOT_BEFORE));
        assertThat(summary.notAfter(), is(NOT_AFTER));
        assertThat(summary.status(), is(CertificateStatus.EXPIRED));
    }

    @Test
    void shouldSummarizeCaWithoutDocumentOrRevocation() {
        final var summary = orgCertificate.toSummary(NOT_BEFORE);

        assertThat(summary.documentReference(), is(nullValue()));
        assertThat(summary.approverName(), is(nullValue()));
        assertThat(summary.revocation(), is(nullValue()));
    }

    @Test
    void shouldSummarizeLeafWithItsDocumentReferenceAndApprover() {
        final var leaf = leafRow("3f2c9a1e-0000-4000-8000-000000000001", "Juan Dela Cruz");

        final var summary = leaf.toSummary(NOT_BEFORE);

        assertThat(summary.documentReference(), is("3f2c9a1e-0000-4000-8000-000000000001"));
        assertThat(summary.approverName(), is("Juan Dela Cruz"));
    }

    @Test
    void shouldSummarizeRevocationWithReasonAndCompromiseTime() {
        final var revokedAt = NOT_BEFORE.plusSeconds(600);
        final var compromisedAt = NOT_BEFORE.plusSeconds(300);
        orgCertificate.setRevokedAt(revokedAt)
                .setRevocationReason(RevocationReason.KEY_COMPROMISE)
                .setCompromisedAt(compromisedAt);

        final var summary = orgCertificate.toSummary(revokedAt);

        assertThat(summary.status(), is(CertificateStatus.REVOKED));
        assertThat(summary.revocation(), is(new Revocation(revokedAt, RevocationReason.KEY_COMPROMISE,
                compromisedAt)));
    }

    @Test
    void shouldTreatRevocationWithoutReasonAsWithdrawn() {
        orgCertificate.setRevokedAt(NOT_BEFORE.plusSeconds(60));

        assertThat(orgCertificate.toSummary(NOT_BEFORE.plusSeconds(60)).revocation().reason(),
                is(RevocationReason.PRIVILEGE_WITHDRAWN));
    }

    @Test
    void shouldBeUsableOnlyWhenActiveUnrevokedAndWithinValidity() {
        assertThat(orgCertificate.isUsableAt(NOT_BEFORE), is(true));
        assertThat(orgCertificate.isUsableAt(NOT_AFTER), is(true));
        assertThat(orgCertificate.isUsableAt(NOT_BEFORE.minusSeconds(1)), is(false));
        assertThat(orgCertificate.isUsableAt(NOT_AFTER.plusSeconds(1)), is(false));
    }

    @Test
    void shouldNotBeUsableOnceRetired() {
        orgCertificate.setActive(false);

        assertThat(orgCertificate.isUsableAt(NOT_BEFORE), is(false));
    }

    @Test
    void shouldBeRetiredOnceInactiveEvenWithinValidity() {
        orgCertificate.setActive(false).setRetiredAt(NOT_BEFORE.plusSeconds(60));

        assertThat(orgCertificate.statusAt(NOT_BEFORE.plusSeconds(120)), is(CertificateStatus.RETIRED));
        assertThat(orgCertificate.statusAt(NOT_AFTER.plusSeconds(1)), is(CertificateStatus.RETIRED));
    }

    @Test
    void shouldReportRevokedOverRetired() {
        orgCertificate.setActive(false).setRevokedAt(NOT_BEFORE.plusSeconds(60));

        assertThat(orgCertificate.statusAt(NOT_BEFORE.plusSeconds(120)), is(CertificateStatus.REVOKED));
    }

    @Test
    void shouldSummarizeWhenItWasRetired() {
        final var retiredAt = NOT_BEFORE.plusSeconds(60);
        orgCertificate.setId(UUID.randomUUID()).setActive(false).setRetiredAt(retiredAt);

        final var summary = orgCertificate.toSummary(NOT_BEFORE.plusSeconds(120));

        assertThat(summary.retiredAt(), is(retiredAt));
        assertThat(summary.status(), is(CertificateStatus.RETIRED));
    }

    @Test
    void shouldSummarizeAnActiveCertificateWithoutRetirement() {
        assertThat(orgCertificate.setId(UUID.randomUUID()).toSummary(NOT_BEFORE).retiredAt(), is(nullValue()));
    }

    @Test
    void shouldNotBeUsableOnceRevoked() {
        orgCertificate.setRevokedAt(NOT_BEFORE);

        assertThat(orgCertificate.isUsableAt(NOT_BEFORE.plusSeconds(1)), is(false));
    }

    private Certificate leafRow(String documentReference, String approverName) {
        final var leafCertificate = certificateAuthority.issueRoot(certificateAuthority.generateKeyPair(),
                SubjectNames.leaf("Barangay Mapping", documentReference, approverName), NOT_BEFORE, NOT_AFTER);
        return Certificate.issued(organizationId, CertificateType.LEAF, leafCertificate, issuerId, CREATED_AT)
                .setId(UUID.randomUUID());
    }
}
