package com.oppshan.securedoc.pki.internal;

import org.bouncycastle.asn1.ASN1String;
import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.asn1.x500.X500NameBuilder;
import org.bouncycastle.asn1.x500.style.BCStyle;
import org.bouncycastle.cert.jcajce.JcaX509CertificateHolder;

import java.security.cert.CertificateEncodingException;
import java.security.cert.X509Certificate;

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

    /**
     * {@code CN=<reference>, OU=Approved by <approver>, O=<organization>,
     * C=PH}: a document's leaf.
     */
    static X500Name leaf(String organizationName, String documentReference, String approverName) {
        return new X500NameBuilder(BCStyle.INSTANCE)
                .addRDN(BCStyle.C, COUNTRY)
                .addRDN(BCStyle.O, organizationName)
                .addRDN(BCStyle.OU, "Approved by " + approverName)
                .addRDN(BCStyle.CN, documentReference)
                .build();
    }

    /**
     * The organization ({@code O}) a certificate was issued to, as the plain
     * value in its subject (special characters unescaped).
     *
     * @throws IllegalStateException when the subject has no single
     *                               organization
     */
    static String organizationOf(X509Certificate certificate) {
        final X500Name subject;
        try {
            subject = new JcaX509CertificateHolder(certificate).getSubject();
        } catch (CertificateEncodingException exception) {
            throw new IllegalStateException("Could not read the certificate's subject", exception);
        }
        final var organizations = subject.getRDNs(BCStyle.O);
        if (organizations.length != 1
                || !(organizations[0].getFirst().getValue() instanceof ASN1String organization)) {
            throw new IllegalStateException("Expected one organization in " + subject);
        }
        return organization.getString();
    }

    private static X500Name subject(String organization, String commonName) {
        return new X500NameBuilder(BCStyle.INSTANCE)
                .addRDN(BCStyle.C, COUNTRY)
                .addRDN(BCStyle.O, organization)
                .addRDN(BCStyle.CN, commonName)
                .build();
    }
}
