package com.oppshan.securedoc.pki.internal;

import com.oppshan.securedoc.pki.api.CertificateType;
import com.oppshan.securedoc.pki.api.PkiException;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;
import org.jboss.logging.Logger;

import java.security.PrivateKey;
import java.security.cert.X509Certificate;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;

/**
 * The SecureDoc root CA, the platform's single trust anchor, which signs
 * each organization's intermediate. Its certificate is the active ROOT row
 * of {@code certificate}; its private key is kept by the {@link KeyVault},
 * under a symmetric key of its own.
 *
 * <p>Without a PKI master key the server runs, but no organization can set
 * up signing. With one, {@link #createIfMissing} (run at startup) creates the
 * root the first time, and refuses to go on if the stored key doesn't open.
 */
@ApplicationScoped
public class PlatformRoot {

    static final int VALIDITY_YEARS = 20;

    private final CertificateRepository certificateRepository;
    private final CertificateAuthority certificateAuthority;
    private final KeyVault keyVault;
    private final Logger logger;

    @Inject
    public PlatformRoot(CertificateRepository certificateRepository,
                        CertificateAuthority certificateAuthority,
                        KeyVault keyVault,
                        Logger logger) {
        this.certificateRepository = certificateRepository;
        this.certificateAuthority = certificateAuthority;
        this.keyVault = keyVault;
        this.logger = logger;
    }

    /**
     * The root's row, when this server can sign with it.
     */
    @Transactional
    public Optional<Certificate> certificate() {
        if (!keyVault.isConfigured()) {
            return Optional.empty();
        }
        return findActiveRoot();
    }

    /**
     * The root's row, certificate and private key, to sign an intermediate.
     *
     * @throws PkiException          {@code ROOT_NOT_CONFIGURED} without a
     *                               master key or a root
     * @throws IllegalStateException when the stored key is missing or
     *                               doesn't open
     */
    @Transactional
    public SigningRoot requireSigningRoot() {
        final var row = certificate()
                .orElseThrow(() -> new PkiException(PkiException.Code.ROOT_NOT_CONFIGURED,
                        "This server can't sign with the SecureDoc root"));
        return new SigningRoot(row, PemEncoding.decodeCertificate(row.getCertificatePem()),
                keyVault.loadPrivateKey(row.getId()));
    }

    /**
     * Creates the root unless one exists, and checks that an existing one's
     * key opens. Does nothing without a master key.
     *
     * @return the root's row, or empty without a master key
     * @throws IllegalStateException when the existing root's key is missing
     *                               or doesn't open
     */
    @Transactional(Transactional.TxType.REQUIRES_NEW)
    public Optional<Certificate> createIfMissing(Instant now) {
        if (!keyVault.isConfigured()) {
            logger.warn("No PKI master key configured (securedoc.pki.master-key) --"
                    + " organizations can't set up document signing");
            return Optional.empty();
        }

        final var existing = findActiveRoot();
        if (existing.isPresent()) {
            keyVault.loadPrivateKey(existing.get().getId());
            logger.infof("Using SecureDoc root %s (serial %s)",
                    existing.get().getSubjectDn(), existing.get().getSerialNumber());
            return existing;
        }

        final var created = createRoot(now);
        logger.infof("Created SecureDoc root %s (serial %s), valid until %s",
                created.getSubjectDn(), created.getSerialNumber(), created.getNotAfter());
        return Optional.of(created);
    }

    private Optional<Certificate> findActiveRoot() {
        return certificateRepository.listActiveByType(CertificateType.ROOT).stream().findFirst();
    }

    private Certificate createRoot(Instant now) {
        final var keyPair = certificateAuthority.generateKeyPair();
        final var notAfter = now.atZone(ZoneOffset.UTC).plusYears(VALIDITY_YEARS).toInstant();
        final var certificate = certificateAuthority.issueRoot(keyPair, SubjectNames.platformRoot(), now, notAfter);
        final var row = certificateRepository.insert(
                Certificate.issued(null, CertificateType.ROOT, certificate, null, now));
        keyVault.storePrivateKey(row.getId(), keyPair.getPrivate(), now);
        return row;
    }

    /**
     * What signing an intermediate needs from the root.
     */
    public record SigningRoot(Certificate row, X509Certificate certificate, PrivateKey privateKey) {
    }
}
