package com.oppshan.securedoc.pki.internal;

import org.bouncycastle.asn1.ASN1ObjectIdentifier;
import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.asn1.x500.style.BCStyle;
import org.junit.jupiter.api.Test;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;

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

    private static String attribute(X500Name subject, ASN1ObjectIdentifier type) {
        return subject.getRDNs(type)[0].getFirst().getValue().toString();
    }
}
