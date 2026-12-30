package com.oppshan.securedoc.pki.internal;

import com.oppshan.securedoc.pki.api.CertificateType;
import com.oppshan.securedoc.pki.api.PkiException;
import com.oppshan.securedoc.pki.api.RevocationReason;
import org.bouncycastle.asn1.ASN1GeneralizedTime;
import org.bouncycastle.asn1.x509.CRLNumber;
import org.bouncycastle.asn1.x509.Extension;
import org.bouncycastle.cert.jcajce.JcaX509ExtensionUtils;
import org.jboss.logging.Logger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.io.ByteArrayInputStream;
import java.math.BigInteger;
import java.net.URI;
import java.security.KeyPair;
import java.security.cert.CRLReason;
import java.security.cert.CertificateFactory;
import java.security.cert.X509CRL;
import java.security.cert.X509Certificate;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.greaterThan;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willReturn;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class LocalRevocationListsTest {

    private static final Instant NOT_BEFORE = Instant.parse("2026-01-01T00:00:00Z");
    private static final Instant NOT_AFTER = Instant.parse("2031-01-01T00:00:00Z");
    private static final Instant NOW = Instant.parse("2026-06-01T08:00:00.750Z");
    private static final Instant REVOKED_AT = Instant.parse("2026-05-20T03:00:00Z");
    private static final Instant COMPROMISED_AT = Instant.parse("2026-05-18T01:30:00Z");
    private static final URI REVOCATION_LIST = URI.create("https://securedoc.example/pki/crl/issuer.crl");

    private final CertificateAuthority certificateAuthority = new CertificateAuthority();
    private final MutableClock clock = new MutableClock(NOW);

    @Mock
    private CertificateRepository certificateRepository;

    @Mock
    private KeyVault keyVault;

    @Mock
    private Logger logger;

    private KeyPair rootKeyPair;
    private X509Certificate rootCertificate;
    private Certificate rootRow;
    private KeyPair intermediateKeyPair;
    private X509Certificate intermediateCertificate;
    private Certificate intermediateRow;
    private List<Certificate> revokedLeaves;
    private LocalRevocationLists revocationLists;

    @BeforeEach
    void setUp() {
        rootKeyPair = certificateAuthority.generateKeyPair();
        rootCertificate = certificateAuthority.issueRoot(rootKeyPair, SubjectNames.platformRoot(),
                NOT_BEFORE, Instant.parse("2046-01-01T00:00:00Z"));
        rootRow = stored(Certificate.issued(null, CertificateType.ROOT, rootCertificate, null, NOT_BEFORE),
                rootKeyPair);

        intermediateKeyPair = certificateAuthority.generateKeyPair();
        intermediateCertificate = certificateAuthority.issueIntermediate(intermediateKeyPair.getPublic(),
                SubjectNames.intermediate("Barangay San Roque", 2026), rootKeyPair.getPrivate(), rootCertificate,
                NOT_BEFORE, NOT_AFTER, REVOCATION_LIST);
        intermediateRow = stored(Certificate.issued(UUID.randomUUID(), CertificateType.INTERMEDIATE,
                intermediateCertificate, rootRow.getId(), NOT_BEFORE), intermediateKeyPair);

        revokedLeaves = new ArrayList<>();
        given(certificateRepository.listRevokedByIssuerCertificateId(intermediateRow.getId()))
                .willAnswer(invocation -> List.copyOf(revokedLeaves));
        given(certificateRepository.listRevokedByIssuerCertificateId(rootRow.getId())).willReturn(List.of());
        given(keyVault.isConfigured()).willReturn(true);
        revocationLists = new LocalRevocationLists(certificateRepository, certificateAuthority, keyVault, clock,
                logger);
    }

    @Nested
    class WhatIsServed {

        @Test
        void anUnknownId_getsNothing() {
            final var unknownId = UUID.randomUUID();
            given(certificateRepository.findById(unknownId)).willReturn(Optional.empty());

            assertThat(revocationLists.revocationList(unknownId).isPresent(), is(false));
            verify(keyVault, never()).loadPrivateKey(any());
        }

        @Test
        void aLeaf_getsNothing() {
            final var leaf = revokedLeaf(RevocationReason.PRIVILEGE_WITHDRAWN, null);
            given(certificateRepository.findById(leaf.getId())).willReturn(Optional.of(leaf));
            given(keyVault.hasPrivateKey(leaf.getId())).willReturn(true);

            assertThat(revocationLists.revocationList(leaf.getId()).isPresent(), is(false));
            verify(keyVault, never()).loadPrivateKey(any());
        }

        @Test
        void anOcspResponder_getsNothing() {
            final var responderKeyPair = certificateAuthority.generateKeyPair();
            final var responderCertificate = certificateAuthority.issueOcspResponder(responderKeyPair.getPublic(),
                    SubjectNames.ocspResponder("Barangay San Roque", 2026), intermediateKeyPair.getPrivate(),
                    intermediateCertificate, NOT_BEFORE, NOT_BEFORE.plus(Duration.ofDays(90)));
            final var responder = stored(Certificate.issued(intermediateRow.getOrganizationId(),
                    CertificateType.OCSP_RESPONDER, responderCertificate, intermediateRow.getId(), NOT_BEFORE),
                    responderKeyPair);

            assertThat(revocationLists.revocationList(responder.getId()).isPresent(), is(false));
            verify(keyVault, never()).loadPrivateKey(responder.getId());
        }

        @Test
        void aCaWhoseKeyWasDeleted_getsNothing() {
            given(keyVault.hasPrivateKey(intermediateRow.getId())).willReturn(false);

            assertThat(revocationLists.revocationList(intermediateRow.getId()).isPresent(), is(false));
            verify(keyVault, never()).loadPrivateKey(any());
        }

        @Test
        void theRoot_getsAListSignedWithItsKey() throws Exception {
            final var crl = crlOf(rootRow);

            crl.verify(rootCertificate.getPublicKey());
            assertThat(crl.getIssuerX500Principal(), is(rootCertificate.getSubjectX500Principal()));
            assertThat(crl.getRevokedCertificates(), is(nullValue()));
        }

        @Test
        void anIntermediate_getsAListOfItsRevokedLeaves() throws Exception {
            final var withdrawn = revokedLeaf(RevocationReason.PRIVILEGE_WITHDRAWN, null);

            final var crl = crlOf(intermediateRow);

            crl.verify(intermediateCertificate.getPublicKey());
            final var entry = crl.getRevokedCertificate(serialOf(withdrawn));
            assertThat(entry.getRevocationDate().toInstant(), is(REVOKED_AT));
            assertThat(entry.getRevocationReason(), is(CRLReason.PRIVILEGE_WITHDRAWN));
        }

        @Test
        void aCompromise_carriesItsInvalidityDate() throws Exception {
            final var compromised = revokedLeaf(RevocationReason.KEY_COMPROMISE, COMPROMISED_AT);

            final var entry = crlOf(intermediateRow).getRevokedCertificate(serialOf(compromised));

            assertThat(entry.getRevocationReason(), is(CRLReason.KEY_COMPROMISE));
            final var invalidityDate = ASN1GeneralizedTime.getInstance(JcaX509ExtensionUtils.parseExtensionValue(
                    entry.getExtensionValue(Extension.invalidityDate.getId())));
            assertThat(invalidityDate.getDate().toInstant(), is(COMPROMISED_AT));
        }

        @Test
        void aRowRevokedWithoutAReason_isListedAsWithdrawn() throws Exception {
            final var noReason = revokedLeaf(null, null);

            final var entry = crlOf(intermediateRow).getRevokedCertificate(serialOf(noReason));

            assertThat(entry.getRevocationReason(), is(CRLReason.PRIVILEGE_WITHDRAWN));
        }

        @Test
        void thisUpdateIsNowInWholeSecondsAndNextUpdateADayLater() throws Exception {
            final var revocationList = revocationLists.revocationList(intermediateRow.getId()).orElseThrow();
            final var crl = decode(revocationList.encoded());

            final var expectedThisUpdate = Instant.parse("2026-06-01T08:00:00Z");
            assertThat(revocationList.thisUpdate(), is(expectedThisUpdate));
            assertThat(revocationList.nextUpdate(),
                    is(expectedThisUpdate.plus(Duration.ofHours(LocalRevocationLists.VALIDITY_HOURS))));
            assertThat(crl.getThisUpdate().toInstant(), is(revocationList.thisUpdate()));
            assertThat(crl.getNextUpdate().toInstant(), is(revocationList.nextUpdate()));
        }

        @Test
        void withoutAMasterKey_refusesAndCachesNothing() {
            given(keyVault.isConfigured()).willReturn(false);

            final var refusal = assertThrows(PkiException.class,
                    () -> revocationLists.revocationList(intermediateRow.getId()));

            assertThat(refusal.getCode(), is(PkiException.Code.ROOT_NOT_CONFIGURED));
            verify(keyVault, never()).loadPrivateKey(any());
            given(keyVault.isConfigured()).willReturn(true);
            assertThat(revocationLists.revocationList(intermediateRow.getId()).isPresent(), is(true));
        }

        @Test
        void whenSigningFails_thePreviousListStaysCached() {
            final var first = revocationLists.revocationList(intermediateRow.getId()).orElseThrow();
            revokedLeaf(RevocationReason.PRIVILEGE_WITHDRAWN, null);
            willThrow(new IllegalStateException("broken")).given(keyVault).loadPrivateKey(intermediateRow.getId());

            assertThrows(IllegalStateException.class, () -> revocationLists.revocationList(intermediateRow.getId()));

            willReturn(intermediateKeyPair.getPrivate()).given(keyVault).loadPrivateKey(intermediateRow.getId());
            revokedLeaves.clear();
            assertArrayEquals(first.encoded(),
                    revocationLists.revocationList(intermediateRow.getId()).orElseThrow().encoded());
        }
    }

    @Nested
    class Caching {

        @Test
        void anUnchangedListIsServedFromTheCache() {
            final var first = revocationLists.revocationList(intermediateRow.getId()).orElseThrow();
            clock.advance(Duration.ofHours(1));

            final var second = revocationLists.revocationList(intermediateRow.getId()).orElseThrow();

            assertArrayEquals(first.encoded(), second.encoded());
            verify(keyVault, times(1)).loadPrivateKey(intermediateRow.getId());
        }

        @Test
        void aNewRevocationIsListedAtOnce() throws Exception {
            final var first = crlOf(intermediateRow);
            final var withdrawn = revokedLeaf(RevocationReason.PRIVILEGE_WITHDRAWN, null);

            final var second = crlOf(intermediateRow);

            assertThat(first.getRevokedCertificate(serialOf(withdrawn)), is(nullValue()));
            assertThat(second.getRevokedCertificate(serialOf(withdrawn)), is(not(nullValue())));
            assertThat(crlNumberOf(second), is(greaterThan(crlNumberOf(first))));
        }

        @Test
        void oneSecondBeforeTheRefreshTime_isStillCached() {
            final var first = revocationLists.revocationList(intermediateRow.getId()).orElseThrow();
            clock.set(first.thisUpdate().plus(Duration.ofHours(LocalRevocationLists.REFRESH_HOURS)).minusSeconds(1));

            final var second = revocationLists.revocationList(intermediateRow.getId()).orElseThrow();

            assertThat(second.thisUpdate(), is(first.thisUpdate()));
        }

        @Test
        void atTheRefreshTime_isSignedAgainWithALargerCrlNumber() throws Exception {
            final var first = revocationLists.revocationList(intermediateRow.getId()).orElseThrow();
            final var refreshAt = first.thisUpdate().plus(Duration.ofHours(LocalRevocationLists.REFRESH_HOURS));
            clock.set(refreshAt);

            final var second = revocationLists.revocationList(intermediateRow.getId()).orElseThrow();

            assertThat(second.thisUpdate(), is(refreshAt));
            assertThat(crlNumberOf(decode(second.encoded())), is(greaterThan(crlNumberOf(decode(first.encoded())))));
        }

        @Test
        void reSigningInTheSameMillisecond_stillRaisesTheCrlNumber() throws Exception {
            final var first = crlOf(intermediateRow);
            revokedLeaf(RevocationReason.PRIVILEGE_WITHDRAWN, null);

            final var second = crlOf(intermediateRow);

            assertThat(crlNumberOf(first), is(BigInteger.valueOf(NOW.toEpochMilli())));
            assertThat(crlNumberOf(second), is(crlNumberOf(first).add(BigInteger.ONE)));
        }

        @Test
        void eachCaHasItsOwnList() throws Exception {
            final var rootList = crlOf(rootRow);
            final var intermediateList = crlOf(intermediateRow);

            rootList.verify(rootCertificate.getPublicKey());
            intermediateList.verify(intermediateCertificate.getPublicKey());
            verify(keyVault, times(1)).loadPrivateKey(rootRow.getId());
            verify(keyVault, times(1)).loadPrivateKey(intermediateRow.getId());
        }
    }

    private Certificate stored(Certificate certificate, KeyPair keyPair) {
        certificate.setId(UUID.randomUUID());
        given(certificateRepository.findById(certificate.getId())).willReturn(Optional.of(certificate));
        given(keyVault.hasPrivateKey(certificate.getId())).willReturn(true);
        given(keyVault.loadPrivateKey(certificate.getId())).willReturn(keyPair.getPrivate());
        return certificate;
    }

    private Certificate revokedLeaf(RevocationReason reason, Instant compromisedAt) {
        final var leafCertificate = certificateAuthority.issueLeaf(certificateAuthority.generateKeyPair().getPublic(),
                SubjectNames.leaf("Barangay San Roque", "doc-ref-" + revokedLeaves.size(), "Ana Reyes"),
                intermediateKeyPair.getPrivate(), intermediateCertificate, NOT_BEFORE, NOT_AFTER, REVOCATION_LIST, null);
        final var leaf = Certificate.issued(intermediateRow.getOrganizationId(), CertificateType.LEAF,
                        leafCertificate, intermediateRow.getId(), NOT_BEFORE)
                .setId(UUID.randomUUID())
                .setRevokedAt(REVOKED_AT)
                .setRevocationReason(reason)
                .setCompromisedAt(compromisedAt);
        revokedLeaves.add(leaf);
        return leaf;
    }

    private X509CRL crlOf(Certificate issuer) throws Exception {
        return decode(revocationLists.revocationList(issuer.getId()).orElseThrow().encoded());
    }

    private static X509CRL decode(byte[] encoded) throws Exception {
        return (X509CRL) CertificateFactory.getInstance("X.509").generateCRL(new ByteArrayInputStream(encoded));
    }

    private static BigInteger serialOf(Certificate certificate) {
        return new BigInteger(certificate.getSerialNumber(), 16);
    }

    private static BigInteger crlNumberOf(X509CRL crl) throws Exception {
        return CRLNumber.getInstance(JcaX509ExtensionUtils.parseExtensionValue(
                crl.getExtensionValue(Extension.cRLNumber.getId()))).getCRLNumber();
    }

    /**
     * A clock the test moves.
     */
    private static final class MutableClock extends Clock {

        private Instant instant;

        private MutableClock(Instant instant) {
            this.instant = instant;
        }

        void set(Instant newInstant) {
            instant = newInstant;
        }

        void advance(Duration duration) {
            instant = instant.plus(duration);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return instant;
        }
    }
}
