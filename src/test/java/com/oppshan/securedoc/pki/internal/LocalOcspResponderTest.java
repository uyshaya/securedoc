package com.oppshan.securedoc.pki.internal;

import com.oppshan.securedoc.pki.api.CertificateType;
import com.oppshan.securedoc.pki.api.OcspAnswer;
import com.oppshan.securedoc.pki.api.RevocationReason;
import org.bouncycastle.asn1.DEROctetString;
import org.bouncycastle.asn1.nist.NISTObjectIdentifiers;
import org.bouncycastle.asn1.ocsp.OCSPObjectIdentifiers;
import org.bouncycastle.asn1.x509.AlgorithmIdentifier;
import org.bouncycastle.asn1.x509.CRLReason;
import org.bouncycastle.asn1.x509.Extension;
import org.bouncycastle.asn1.x509.Extensions;
import org.bouncycastle.cert.jcajce.JcaX509CertificateHolder;
import org.bouncycastle.cert.ocsp.BasicOCSPResp;
import org.bouncycastle.cert.ocsp.CertificateID;
import org.bouncycastle.cert.ocsp.OCSPReqBuilder;
import org.bouncycastle.cert.ocsp.OCSPResp;
import org.bouncycastle.cert.ocsp.OCSPRespBuilder;
import org.bouncycastle.cert.ocsp.RevokedStatus;
import org.bouncycastle.cert.ocsp.SingleResp;
import org.bouncycastle.cert.ocsp.UnknownStatus;
import org.bouncycastle.jce.provider.BouncyCastleProvider;
import org.bouncycastle.operator.DigestCalculatorProvider;
import org.bouncycastle.operator.jcajce.JcaContentVerifierProviderBuilder;
import org.bouncycastle.operator.jcajce.JcaDigestCalculatorProviderBuilder;
import org.jboss.logging.Logger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.io.IOException;
import java.math.BigInteger;
import java.net.URI;
import java.security.KeyPair;
import java.security.Provider;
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
import static org.hamcrest.Matchers.instanceOf;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willReturn;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class LocalOcspResponderTest {

    private static final Instant NOT_BEFORE = Instant.parse("2026-01-01T00:00:00Z");
    private static final Instant NOT_AFTER = Instant.parse("2031-01-01T00:00:00Z");
    private static final Instant NOW = Instant.parse("2026-06-01T08:00:00.750Z");
    private static final Instant WHOLE_NOW = Instant.parse("2026-06-01T08:00:00Z");
    private static final Instant REVOKED_AT = Instant.parse("2026-05-20T03:00:00Z");
    private static final URI REVOCATION_LIST = URI.create("https://securedoc.example/pki/crl/issuer.crl");
    private static final int MAX_CACHED = 3;

    private final CertificateAuthority certificateAuthority = new CertificateAuthority();
    private final Provider provider = new BouncyCastleProvider();
    private final MutableClock clock = new MutableClock(NOW);

    @Mock
    private CertificateRepository certificateRepository;

    @Mock
    private KeyVault keyVault;

    private DigestCalculatorProvider digestCalculatorProvider;
    private KeyPair rootKeyPair;
    private X509Certificate rootCertificate;
    private KeyPair intermediateKeyPair;
    private X509Certificate intermediateCertificate;
    private Certificate intermediateRow;
    private List<Certificate> responders;
    private Certificate responderRow;
    private X509Certificate responderCertificate;
    private LocalOcspResponder ocspResponder;

    @BeforeEach
    void setUp() throws Exception {
        digestCalculatorProvider = new JcaDigestCalculatorProviderBuilder().setProvider(provider).build();
        rootKeyPair = certificateAuthority.generateKeyPair();
        rootCertificate = certificateAuthority.issueRoot(rootKeyPair, SubjectNames.platformRoot(), NOT_BEFORE,
                Instant.parse("2046-01-01T00:00:00Z"));
        intermediateKeyPair = certificateAuthority.generateKeyPair();
        intermediateCertificate = certificateAuthority.issueIntermediate(intermediateKeyPair.getPublic(),
                SubjectNames.intermediate("Barangay San Roque", 2026), rootKeyPair.getPrivate(), rootCertificate,
                NOT_BEFORE, NOT_AFTER, REVOCATION_LIST);
        intermediateRow = stored(Certificate.issued(UUID.randomUUID(), CertificateType.INTERMEDIATE,
                intermediateCertificate, UUID.randomUUID(), NOT_BEFORE));
        responders = new ArrayList<>();
        responderRow = addResponder(NOT_BEFORE, NOT_BEFORE.plus(Duration.ofDays(200)));
        responderCertificate = PemEncoding.decodeCertificate(responderRow.getCertificatePem());

        given(certificateRepository.listBySerialNumber(any())).willReturn(List.of());
        given(certificateRepository.listValidAt(CertificateType.INTERMEDIATE, NOW)).willReturn(List.of(intermediateRow));
        given(certificateRepository.listByIssuerCertificateIdAndType(intermediateRow.getId(),
                CertificateType.OCSP_RESPONDER)).willAnswer(invocation -> List.copyOf(responders));
        given(keyVault.isConfigured()).willReturn(true);
        ocspResponder = new LocalOcspResponder(certificateRepository, keyVault, clock, MAX_CACHED,
                Logger.getLogger(LocalOcspResponderTest.class));
    }

    @Nested
    class Answers {

        @Test
        void anUnrevokedLeaf_isGood() throws Exception {
            final var leaf = leafRow();

            final var single = singleResponse(ocspResponder.respond(request(leaf)));

            assertThat(single.getCertStatus(), is(nullValue()));
        }

        @Test
        void theAnswerIsSignedByTheResponderAndCarriesItsCertificate() throws Exception {
            final var answer = ocspResponder.respond(request(leafRow()));

            final var basic = basicResponse(answer);
            assertThat(basic.isSignatureValid(new JcaContentVerifierProviderBuilder().setProvider(provider)
                    .build(responderCertificate.getPublicKey())), is(true));
            assertThat(basic.getCerts().length, is(1));
            assertThat(basic.getCerts()[0], is(new JcaX509CertificateHolder(responderCertificate)));
            assertThat(basic.getSignatureAlgOID().getId(), is("1.2.840.10045.4.3.2"));
        }

        @Test
        void theAnswerHoldsForADayFromNowInWholeSeconds() throws Exception {
            final var answer = ocspResponder.respond(request(leafRow()));

            assertThat(answer.successful(), is(true));
            assertThat(answer.thisUpdate(), is(WHOLE_NOW));
            assertThat(answer.nextUpdate(), is(WHOLE_NOW.plus(Duration.ofHours(LocalOcspResponder.VALIDITY_HOURS))));
            final var single = singleResponse(answer);
            assertThat(single.getThisUpdate().toInstant(), is(WHOLE_NOW));
            assertThat(single.getNextUpdate().toInstant(), is(answer.nextUpdate()));
            assertThat(basicResponse(answer).getProducedAt().toInstant(), is(WHOLE_NOW));
        }

        @Test
        void aRevokedLeaf_isRevokedWithItsTimeAndReason() throws Exception {
            final var leaf = leafRow().setRevokedAt(REVOKED_AT)
                    .setRevocationReason(RevocationReason.PRIVILEGE_WITHDRAWN);

            final var status = singleResponse(ocspResponder.respond(request(leaf))).getCertStatus();

            assertThat(status, is(instanceOf(RevokedStatus.class)));
            final var revoked = (RevokedStatus) status;
            assertThat(revoked.getRevocationTime().toInstant(), is(REVOKED_AT));
            assertThat(revoked.getRevocationReason(), is(CRLReason.privilegeWithdrawn));
        }

        @ParameterizedTest
        @EnumSource(RevocationReason.class)
        void everyReason_mapsToItsCrlReasonCode(RevocationReason reason) throws Exception {
            final var leaf = leafRow().setRevokedAt(REVOKED_AT).setRevocationReason(reason);

            final var revoked = (RevokedStatus) singleResponse(ocspResponder.respond(request(leaf))).getCertStatus();

            assertThat(revoked.getRevocationReason(), is(CertificateAuthority.reasonCode(reason)));
        }

        @Test
        void aRowRevokedWithoutAReason_isRevokedAsWithdrawn() throws Exception {
            final var leaf = leafRow().setRevokedAt(REVOKED_AT);

            final var revoked = (RevokedStatus) singleResponse(ocspResponder.respond(request(leaf))).getCertStatus();

            assertThat(revoked.getRevocationReason(), is(CRLReason.privilegeWithdrawn));
        }

        @Test
        void aSerialTheIntermediateNeverIssued_isUnknown() throws Exception {
            final var request = request(intermediateCertificate, BigInteger.valueOf(42), CertificateID.HASH_SHA1);

            final var single = singleResponse(ocspResponder.respond(request));

            assertThat(single.getCertStatus(), is(instanceOf(UnknownStatus.class)));
        }

        @Test
        void aSha256Request_isAnsweredWithTheSameCertificateId() throws Exception {
            final var leaf = leafRow();
            final var sha256 = new AlgorithmIdentifier(NISTObjectIdentifiers.id_sha256);
            final var certificateId = certificateIdOf(intermediateCertificate, serialOf(leaf), sha256);

            final var single = singleResponse(ocspResponder.respond(encode(certificateId, null)));

            assertThat(single.getCertID(), is(certificateId));
            assertThat(single.getCertStatus(), is(nullValue()));
        }

        @Test
        void aNonceInTheRequest_isIgnored() throws Exception {
            final var leaf = leafRow();
            final var certificateId = certificateIdOf(intermediateCertificate, serialOf(leaf), CertificateID.HASH_SHA1);

            final var answer = ocspResponder.respond(encode(certificateId, new byte[]{1, 2, 3, 4, 5, 6, 7, 8}));

            assertThat(answer.successful(), is(true));
            assertThat(basicResponse(answer).getExtension(OCSPObjectIdentifiers.id_pkix_ocsp_nonce), is(nullValue()));
        }

        @Test
        void aRevokedIntermediatesLeaf_isStillAnswered() throws Exception {
            intermediateRow.setRevokedAt(REVOKED_AT).setRevocationReason(RevocationReason.KEY_COMPROMISE);
            final var leaf = leafRow();

            assertThat(singleResponse(ocspResponder.respond(request(leaf))).getCertStatus(), is(nullValue()));
        }

        @Test
        void theLongestUsableResponderSigns() throws Exception {
            final var retired = addResponder(NOT_BEFORE, NOT_BEFORE.plus(Duration.ofDays(300))).setActive(false);
            responders.remove(retired);
            responders.addFirst(retired);

            final var basic = basicResponse(ocspResponder.respond(request(leafRow())));

            assertThat(basic.getCerts()[0], is(new JcaX509CertificateHolder(responderCertificate)));
        }
    }

    @Nested
    class Refusals {

        @Test
        void bytesThatAreNotARequest_areMalformed() {
            assertStatus(ocspResponder.respond(new byte[]{1, 2, 3}), OCSPRespBuilder.MALFORMED_REQUEST);
        }

        @Test
        void anEmptyRequest_isMalformed() {
            assertStatus(ocspResponder.respond(new byte[0]), OCSPRespBuilder.MALFORMED_REQUEST);
        }

        @Test
        void aRequestForTwoCertificates_isMalformed() throws Exception {
            final var builder = new OCSPReqBuilder();
            builder.addRequest(certificateIdOf(intermediateCertificate, serialOf(leafRow()), CertificateID.HASH_SHA1));
            builder.addRequest(certificateIdOf(intermediateCertificate, serialOf(leafRow()), CertificateID.HASH_SHA1));

            assertStatus(ocspResponder.respond(builder.build().getEncoded()), OCSPRespBuilder.MALFORMED_REQUEST);
        }

        @Test
        void aRequestWithAnUnsupportedHash_isMalformed() throws Exception {
            final var sha384 = new AlgorithmIdentifier(NISTObjectIdentifiers.id_sha384);
            final var certificateId = certificateIdOf(intermediateCertificate, serialOf(leafRow()), sha384);

            assertStatus(ocspResponder.respond(encode(certificateId, null)), OCSPRespBuilder.MALFORMED_REQUEST);
            verify(keyVault, never()).loadPrivateKey(any());
        }

        @Test
        void anIssuerSecureDocDoesntAnswerFor_isUnauthorized() throws Exception {
            final var request = request(rootCertificate, BigInteger.valueOf(42), CertificateID.HASH_SHA1);

            assertStatus(ocspResponder.respond(request), OCSPRespBuilder.UNAUTHORIZED);
        }

        @Test
        void aLeafAskedAboutUnderTheWrongIssuer_isUnauthorized() throws Exception {
            final var leaf = leafRow();

            assertStatus(ocspResponder.respond(request(rootCertificate, serialOf(leaf), CertificateID.HASH_SHA1)),
                    OCSPRespBuilder.UNAUTHORIZED);
        }

        @Test
        void anIntermediateAskedAboutUnderTheRoot_isUnauthorized() throws Exception {
            final var serial = intermediateCertificate.getSerialNumber();
            given(certificateRepository.listBySerialNumber(serial.toString(16))).willReturn(List.of(intermediateRow));
            stored(Certificate.issued(null, CertificateType.ROOT, rootCertificate, null, NOT_BEFORE)
                    .setId(intermediateRow.getIssuerCertificateId()));

            assertStatus(ocspResponder.respond(request(rootCertificate, serial, CertificateID.HASH_SHA1)),
                    OCSPRespBuilder.UNAUTHORIZED);
        }

        @Test
        void aValidIntermediateWithNoUsableResponder_saysTryLater() throws Exception {
            final var leaf = leafRow();
            responders.clear();

            assertStatus(ocspResponder.respond(request(leaf)), OCSPRespBuilder.TRY_LATER);
        }

        @Test
        void onlyAnExpiredResponder_saysTryLater() throws Exception {
            final var leaf = leafRow();
            responders.clear();
            addResponder(NOT_BEFORE, NOW.minusSeconds(1));

            assertStatus(ocspResponder.respond(request(leaf)), OCSPRespBuilder.TRY_LATER);
        }

        @Test
        void anExpiredIntermediatesLeaf_isUnauthorized() throws Exception {
            final var leaf = leafRow();
            responders.clear();
            clock.set(NOT_AFTER.plusSeconds(1));

            assertStatus(ocspResponder.respond(request(leaf)), OCSPRespBuilder.UNAUTHORIZED);
        }

        @Test
        void withoutAMasterKey_saysTryLater() throws Exception {
            final var leaf = leafRow();
            given(keyVault.isConfigured()).willReturn(false);

            assertStatus(ocspResponder.respond(request(leaf)), OCSPRespBuilder.TRY_LATER);
            verify(keyVault, never()).loadPrivateKey(any());
        }

        @Test
        void whenTheDatabaseFails_isAnInternalError() throws Exception {
            given(certificateRepository.listBySerialNumber(any())).willThrow(new IllegalStateException("db down"));

            assertStatus(ocspResponder.respond(request(intermediateCertificate, BigInteger.TEN,
                    CertificateID.HASH_SHA1)), OCSPRespBuilder.INTERNAL_ERROR);
        }

        @Test
        void whenTheResponderKeyWontOpen_isAnInternalError() throws Exception {
            final var leaf = leafRow();
            given(keyVault.loadPrivateKey(responderRow.getId())).willThrow(new IllegalStateException("wrong key"));

            assertStatus(ocspResponder.respond(request(leaf)), OCSPRespBuilder.INTERNAL_ERROR);
        }
    }

    @Nested
    class Caching {

        @Test
        void theSameQuestion_isAnsweredFromTheCache() throws Exception {
            final var leaf = leafRow();
            final var first = ocspResponder.respond(request(leaf));
            clock.set(NOW.plus(Duration.ofHours(1)));

            final var second = ocspResponder.respond(request(leaf));

            assertArrayEquals(first.encoded(), second.encoded());
            verify(keyVault, times(1)).loadPrivateKey(responderRow.getId());
        }

        @Test
        void aRevocation_isAnsweredAtOnce() throws Exception {
            final var leaf = leafRow();
            ocspResponder.respond(request(leaf));
            leaf.setRevokedAt(REVOKED_AT).setRevocationReason(RevocationReason.PRIVILEGE_WITHDRAWN);

            final var status = singleResponse(ocspResponder.respond(request(leaf))).getCertStatus();

            assertThat(status, is(instanceOf(RevokedStatus.class)));
        }

        @Test
        void aNewResponder_signsTheNextAnswer() throws Exception {
            final var leaf = leafRow();
            ocspResponder.respond(request(leaf));
            final var replacement = addResponder(NOW.minusSeconds(60), NOW.plus(Duration.ofDays(400)));
            responders.remove(replacement);
            responders.addFirst(replacement);

            final var basic = basicResponse(ocspResponder.respond(request(leaf)));

            assertThat(basic.getCerts()[0], is(new JcaX509CertificateHolder(
                    PemEncoding.decodeCertificate(replacement.getCertificatePem()))));
        }

        @Test
        void oneSecondBeforeTheRefreshTime_isStillCached() throws Exception {
            final var leaf = leafRow();
            final var first = ocspResponder.respond(request(leaf));
            clock.set(WHOLE_NOW.plus(Duration.ofHours(LocalOcspResponder.REFRESH_HOURS)).minusSeconds(1));

            assertThat(ocspResponder.respond(request(leaf)).thisUpdate(), is(first.thisUpdate()));
        }

        @Test
        void atTheRefreshTime_isSignedAgain() throws Exception {
            final var leaf = leafRow();
            ocspResponder.respond(request(leaf));
            final var refreshAt = WHOLE_NOW.plus(Duration.ofHours(LocalOcspResponder.REFRESH_HOURS));
            clock.set(refreshAt);

            assertThat(ocspResponder.respond(request(leaf)).thisUpdate(), is(refreshAt));
        }

        @Test
        void aSha1AndASha256Question_areCachedApart() throws Exception {
            final var leaf = leafRow();
            final var sha256 = new AlgorithmIdentifier(NISTObjectIdentifiers.id_sha256);
            ocspResponder.respond(request(leaf));

            final var single = singleResponse(ocspResponder.respond(encode(
                    certificateIdOf(intermediateCertificate, serialOf(leaf), sha256), null)));

            assertThat(single.getCertID().getHashAlgOID(), is(NISTObjectIdentifiers.id_sha256));
            verify(keyVault, times(2)).loadPrivateKey(responderRow.getId());
        }

        @Test
        void whenTheCacheIsFull_itStartsOver() throws Exception {
            final var first = leafRow();
            ocspResponder.respond(request(first));
            for (int count = 1; count < MAX_CACHED; count++) {
                ocspResponder.respond(request(leafRow()));
            }
            ocspResponder.respond(request(leafRow()));

            ocspResponder.respond(request(first));

            verify(keyVault, times(MAX_CACHED + 2)).loadPrivateKey(responderRow.getId());
        }

        @Test
        void refusalsAreNotCached() throws Exception {
            final var leaf = leafRow();
            given(keyVault.isConfigured()).willReturn(false);
            ocspResponder.respond(request(leaf));
            given(keyVault.isConfigured()).willReturn(true);

            assertThat(ocspResponder.respond(request(leaf)).successful(), is(true));
        }
    }

    private Certificate stored(Certificate certificate) {
        if (certificate.getId() == null) {
            certificate.setId(UUID.randomUUID());
        }
        given(certificateRepository.findById(certificate.getId())).willReturn(Optional.of(certificate));
        return certificate;
    }

    private Certificate addResponder(Instant notBefore, Instant notAfter) {
        final var keyPair = certificateAuthority.generateKeyPair();
        final var certificate = certificateAuthority.issueOcspResponder(keyPair.getPublic(),
                SubjectNames.ocspResponder("Barangay San Roque", 2026), intermediateKeyPair.getPrivate(),
                intermediateCertificate, notBefore, notAfter);
        final var responder = stored(Certificate.issued(intermediateRow.getOrganizationId(),
                CertificateType.OCSP_RESPONDER, certificate, intermediateRow.getId(), notBefore));
        willReturn(keyPair.getPrivate()).given(keyVault).loadPrivateKey(responder.getId());
        responders.add(responder);
        return responder;
    }

    private Certificate leafRow() {
        final var leafCertificate = certificateAuthority.issueLeaf(certificateAuthority.generateKeyPair().getPublic(),
                SubjectNames.leaf("Barangay San Roque", "REQ-" + System.nanoTime(), "Ana Reyes"),
                intermediateKeyPair.getPrivate(), intermediateCertificate, NOT_BEFORE, NOT_AFTER, REVOCATION_LIST,
                null);
        final var leaf = stored(Certificate.issued(intermediateRow.getOrganizationId(), CertificateType.LEAF,
                leafCertificate, intermediateRow.getId(), NOT_BEFORE));
        given(certificateRepository.listBySerialNumber(leaf.getSerialNumber())).willReturn(List.of(leaf));
        return leaf;
    }

    private byte[] request(Certificate leaf) throws Exception {
        return request(intermediateCertificate, serialOf(leaf), CertificateID.HASH_SHA1);
    }

    private byte[] request(X509Certificate issuer, BigInteger serial, AlgorithmIdentifier hash) throws Exception {
        return encode(certificateIdOf(issuer, serial, hash), null);
    }

    private CertificateID certificateIdOf(X509Certificate issuer, BigInteger serial, AlgorithmIdentifier hash)
            throws Exception {
        return new CertificateID(digestCalculatorProvider.get(hash), new JcaX509CertificateHolder(issuer), serial);
    }

    private static byte[] encode(CertificateID certificateId, byte[] nonce) throws Exception {
        final var builder = new OCSPReqBuilder().addRequest(certificateId);
        if (nonce != null) {
            builder.setRequestExtensions(new Extensions(new Extension(OCSPObjectIdentifiers.id_pkix_ocsp_nonce,
                    false, new DEROctetString(nonce))));
        }
        return builder.build().getEncoded();
    }

    private static BigInteger serialOf(Certificate certificate) {
        return new BigInteger(certificate.getSerialNumber(), 16);
    }

    private static BasicOCSPResp basicResponse(OcspAnswer answer) throws Exception {
        final var response = new OCSPResp(answer.encoded());
        assertThat(response.getStatus(), is(OCSPRespBuilder.SUCCESSFUL));
        return (BasicOCSPResp) response.getResponseObject();
    }

    private static SingleResp singleResponse(OcspAnswer answer) throws Exception {
        final var responses = basicResponse(answer).getResponses();
        assertThat(responses.length, is(1));
        return responses[0];
    }

    private static void assertStatus(OcspAnswer answer, int status) {
        try {
            assertThat(new OCSPResp(answer.encoded()).getStatus(), is(status));
        } catch (IOException exception) {
            throw new AssertionError("not an OCSP response", exception);
        }
        assertThat(answer.successful(), is(false));
        assertThat(answer.thisUpdate(), is(nullValue()));
        assertThat(answer.nextUpdate(), is(nullValue()));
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
