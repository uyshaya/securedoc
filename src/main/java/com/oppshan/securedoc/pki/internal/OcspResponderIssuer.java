package com.oppshan.securedoc.pki.internal;

import com.oppshan.securedoc.pki.api.CertificateType;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;

/**
 * Issues an intermediate's OCSP responder certificate, whose key signs the
 * OCSP answers about the intermediate's certificates. The certificate row
 * and its stored key are written in the caller's transaction, so both
 * commit or neither does.
 */
@ApplicationScoped
public class OcspResponderIssuer {

    static final Duration VALIDITY = Duration.ofDays(90);

    private final CertificateRepository certificateRepository;
    private final CertificateAuthority certificateAuthority;
    private final KeyVault keyVault;

    @Inject
    public OcspResponderIssuer(CertificateRepository certificateRepository,
                               CertificateAuthority certificateAuthority,
                               KeyVault keyVault) {
        this.certificateRepository = certificateRepository;
        this.certificateAuthority = certificateAuthority;
        this.keyVault = keyVault;
    }

    /**
     * Valid from {@code now} for 90 days, or until the intermediate expires
     * if that's sooner. Signed with the intermediate's stored key, so it
     * needs the master key.
     *
     * @param now whole seconds
     * @return the new responder's row
     */
    @Transactional
    public Certificate issue(Certificate intermediate, Instant now) {
        final var intermediateCertificate = PemEncoding.decodeCertificate(intermediate.getCertificatePem());
        final var intermediateKey = keyVault.loadPrivateKey(intermediate.getId());
        final var keyPair = certificateAuthority.generateKeyPair();
        final var subject = SubjectNames.ocspResponder(SubjectNames.organizationOf(intermediateCertificate),
                now.atZone(ZoneOffset.UTC).getYear());
        final var certificate = certificateAuthority.issueOcspResponder(keyPair.getPublic(), subject,
                intermediateKey, intermediateCertificate, now, notAfterFor(intermediate, now));
        final var responder = certificateRepository.insert(Certificate.issued(intermediate.getOrganizationId(),
                CertificateType.OCSP_RESPONDER, certificate, intermediate.getId(), now));
        keyVault.storePrivateKey(responder.getId(), keyPair.getPrivate(), now);
        return responder;
    }

    /**
     * The end of validity of a responder issued at {@code now}: 90 days on,
     * capped at the intermediate's own expiry.
     */
    Instant notAfterFor(Certificate intermediate, Instant now) {
        final var ninetyDays = now.plus(VALIDITY);
        return ninetyDays.isBefore(intermediate.getNotAfter()) ? ninetyDays : intermediate.getNotAfter();
    }
}
