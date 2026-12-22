package com.oppshan.securedoc.pki.internal;

import org.bouncycastle.openssl.jcajce.JcaPEMWriter;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.security.cert.CertificateException;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;

/**
 * PEM text for certificates and public keys, as stored in
 * {@code certificate.certificate_pem} and {@code public_key}, and back.
 */
final class PemEncoding {

    private PemEncoding() {
    }

    /**
     * @param value an {@code X509Certificate} or {@code PublicKey}
     */
    static String encode(Object value) {
        final var output = new StringWriter();
        try (final var pemWriter = new JcaPEMWriter(output)) {
            pemWriter.writeObject(value);
        } catch (IOException exception) {
            throw new IllegalStateException("Could not PEM-encode " + value.getClass().getSimpleName(), exception);
        }
        return output.toString();
    }

    /**
     * @throws IllegalStateException when the text isn't a PEM certificate
     */
    static X509Certificate decodeCertificate(String pem) {
        try {
            return (X509Certificate) CertificateFactory.getInstance("X.509")
                    .generateCertificate(new ByteArrayInputStream(pem.getBytes(StandardCharsets.US_ASCII)));
        } catch (CertificateException exception) {
            throw new IllegalStateException("Could not read a PEM certificate", exception);
        }
    }
}
