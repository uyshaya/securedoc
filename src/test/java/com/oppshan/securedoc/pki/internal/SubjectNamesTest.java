package com.oppshan.securedoc.pki.internal;

import org.bouncycastle.asn1.ASN1ObjectIdentifier;
import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.asn1.x500.style.BCStyle;
import org.junit.jupiter.api.Test;

import java.security.cert.X509Certificate;
import java.time.Instant;
import java.util.Optional;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.assertThrows;

class SubjectNamesTest {

    @Test
    void shouldNamePlatformRootAfterSecureDoc() {
        final var subject = SubjectNames.platformRoot();

        assertThat(attribute(subject, BCStyle.CN), is("SecureDoc Root CA"));
        assertThat(attribute(subject, BCStyle.O), is("SecureDoc"));
        assertThat(attribute(subject, BCStyle.C), is("PH"));
    }

    @Test
    void shouldNameIntermediateAfterOrganizationAndYear() {
        final var subject = SubjectNames.intermediate("Barangay San Roque", 2026);

        assertThat(attribute(subject, BCStyle.CN), is("Barangay San Roque Issuing CA 2026"));
        assertThat(attribute(subject, BCStyle.O), is("Barangay San Roque"));
        assertThat(attribute(subject, BCStyle.C), is("PH"));
    }

    @Test
    void shouldKeepSpecialCharactersAsPartOfTheValue() {
        final var organizationName = "Brgy. Poblacion, \"North\" + O=Fake; C=US";

        final var subject = SubjectNames.intermediate(organizationName, 2026);

        assertThat(subject.getRDNs().length, is(3));
        assertThat(attribute(subject, BCStyle.O), is(organizationName));
        assertThat(attribute(subject, BCStyle.C), is("PH"));
    }

    @Test
    void shouldNameLeafAfterReferenceApproverAndOrganization() {
        final var subject = SubjectNames.leaf("Barangay San Roque", "REQ-2026-0001", "Maria Santos");

        assertThat(attribute(subject, BCStyle.CN), is("REQ-2026-0001"));
        assertThat(attribute(subject, BCStyle.OU), is("Approved by Maria Santos"));
        assertThat(attribute(subject, BCStyle.O), is("Barangay San Roque"));
        assertThat(attribute(subject, BCStyle.C), is("PH"));
    }

    @Test
    void shouldKeepSpecialCharactersOfApproverAsPartOfTheValue() {
        final var approverName = "Dela Cruz, Juan \"Jun\" + CN=Fake";

        final var subject = SubjectNames.leaf("Barangay San Roque", "REQ-2026-0001", approverName);

        assertThat(subject.getRDNs().length, is(4));
        assertThat(attribute(subject, BCStyle.OU), is("Approved by " + approverName));
    }

    @Test
    void organizationOf_returnsThePlainOrganizationValue() {
        final var organizationName = "Brgy. Poblacion, \"North\" + O=Fake; C=US";

        final var organization = SubjectNames.organizationOf(certificateFor(
                SubjectNames.intermediate(organizationName, 2026)));

        assertThat(organization, is(organizationName));
    }

    @Test
    void organizationOf_refusesSubjectWithoutOrganization() {
        final var certificate = certificateFor(new X500Name("CN=No Organization, C=PH"));

        assertThrows(IllegalStateException.class, () -> SubjectNames.organizationOf(certificate));
    }

    @Test
    void approverOf_returnsTheApproverNamedInALeaf() {
        final var certificate = certificateFor(SubjectNames.leaf("Barangay San Roque", "REQ-1",
                "Dela Cruz, Juan \"Jun\" Jr."));

        assertThat(SubjectNames.approverOf(certificate), is(Optional.of("Dela Cruz, Juan \"Jun\" Jr.")));
    }

    @Test
    void approverOf_isEmptyWithoutAnOrganizationalUnit() {
        final var certificate = certificateFor(SubjectNames.intermediate("Barangay San Roque", 2026));

        assertThat(SubjectNames.approverOf(certificate), is(Optional.empty()));
    }

    @Test
    void approverOf_isEmptyWhenTheUnitIsNotAnApproval() {
        final var certificate = certificateFor(new X500Name("CN=REQ-1, OU=Records Section, O=Barangay, C=PH"));

        assertThat(SubjectNames.approverOf(certificate), is(Optional.empty()));
    }

    private static X509Certificate certificateFor(X500Name subject) {
        final var certificateAuthority = new CertificateAuthority();
        final var keyPair = certificateAuthority.generateKeyPair();
        final var now = Instant.parse("2026-01-01T00:00:00Z");
        return certificateAuthority.issueRoot(keyPair, subject, now, now.plusSeconds(3600));
    }

    private static String attribute(X500Name subject, ASN1ObjectIdentifier type) {
        return subject.getRDNs(type)[0].getFirst().getValue().toString();
    }
}
