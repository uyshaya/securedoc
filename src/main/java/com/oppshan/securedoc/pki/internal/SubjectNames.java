package com.oppshan.securedoc.pki.internal;

import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.asn1.x500.X500NameBuilder;
import org.bouncycastle.asn1.x500.style.BCStyle;

/**
 * Certificate subject names. Names are built attribute by attribute, so
 * commas, quotes or other special characters in an organization name are
 * encoded as values, never parsed as name syntax.
 */
final class SubjectNames {

    static final String PLATFORM_NAME = "SecureDoc";
    private static final String COUNTRY = "PH";

    private SubjectNames() {
    }

    /**
     * {@code CN=SecureDoc Root CA, O=SecureDoc, C=PH}: the platform's single
     * trust anchor.
     */
    static X500Name platformRoot() {
        return subject(PLATFORM_NAME, PLATFORM_NAME + " Root CA");
    }

    /**
     * {@code CN=<organization> Issuing CA <year>, O=<organization>, C=PH}:
     * an organization's intermediate.
     */
    static X500Name intermediate(String organizationName, int year) {
        return subject(organizationName, organizationName + " Issuing CA " + year);
    }

    private static X500Name subject(String organization, String commonName) {
        return new X500NameBuilder(BCStyle.INSTANCE)
                .addRDN(BCStyle.C, COUNTRY)
                .addRDN(BCStyle.O, organization)
                .addRDN(BCStyle.CN, commonName)
                .build();
    }
}
