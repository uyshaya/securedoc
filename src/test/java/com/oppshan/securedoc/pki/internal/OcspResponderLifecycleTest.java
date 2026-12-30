package com.oppshan.securedoc.pki.internal;

import com.oppshan.securedoc.pki.api.CertificateType;
import com.oppshan.securedoc.pki.api.RevocationReason;
import org.jboss.logging.Logger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.nullValue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/**
 * Rules of {@link OcspResponderLifecycle} with plain certificate rows; the
 * issuer is mocked, since {@code OcspResponderIssuerTest} covers what it
 * signs.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class OcspResponderLifecycleTest {

    private static final Instant NOT_BEFORE = Instant.parse("2026-01-01T00:00:00Z");
    private static final Instant NOT_AFTER = Instant.parse("2031-01-01T00:00:00Z");
    private static final Instant NOW = Instant.parse("2026-06-01T08:00:00Z");

    @Mock
    private CertificateRepository certificateRepository;

    @Mock
    private OcspResponderIssuer ocspResponderIssuer;

    private OcspResponderLifecycle lifecycle;
    private UUID organizationId;
    private Certificate intermediate;
    private List<Certificate> responders;

    @BeforeEach
    void setUp() {
        lifecycle = new OcspResponderLifecycle(certificateRepository, ocspResponderIssuer,
                Logger.getLogger(OcspResponderLifecycleTest.class));
        organizationId = UUID.randomUUID();
        intermediate = row(CertificateType.INTERMEDIATE, NOT_BEFORE, NOT_AFTER);
        responders = new ArrayList<>();
        given(certificateRepository.findById(intermediate.getId())).willReturn(Optional.of(intermediate));
        given(certificateRepository.listByIssuerCertificateIdAndType(intermediate.getId(),
                CertificateType.OCSP_RESPONDER)).willAnswer(invocation -> List.copyOf(responders));
        given(certificateRepository.retire(any(), any())).willReturn(1);
        given(ocspResponderIssuer.issue(any(Certificate.class), any(Instant.class))).willAnswer(invocation ->
                row(CertificateType.OCSP_RESPONDER, invocation.getArgument(1),
                        invocation.<Instant>getArgument(1).plus(Duration.ofDays(90))));
        given(ocspResponderIssuer.notAfterFor(any(Certificate.class), any(Instant.class))).willAnswer(invocation -> {
            final var ninetyDays = invocation.<Instant>getArgument(1).plus(Duration.ofDays(90));
            final var intermediateNotAfter = invocation.<Certificate>getArgument(0).getNotAfter();
            return ninetyDays.isBefore(intermediateNotAfter) ? ninetyDays : intermediateNotAfter;
        });
    }

    @Test
    void listValidIntermediateIds_listsThoseValidNowWhateverTheirState() {
        final var retired = row(CertificateType.INTERMEDIATE, NOT_BEFORE, NOT_AFTER).setActive(false);
        given(certificateRepository.listValidAt(CertificateType.INTERMEDIATE, NOW))
                .willReturn(List.of(intermediate, retired));

        assertThat(lifecycle.listValidIntermediateIds(NOW), contains(intermediate.getId(), retired.getId()));
    }

    @Nested
    class FirstResponder {

        @Test
        void withNoResponder_issuesOne() {
            final var renewal = lifecycle.ensureResponder(intermediate.getId(), NOW).orElseThrow();

            verify(ocspResponderIssuer).issue(intermediate, NOW);
            verify(certificateRepository, never()).retire(any(), any());
            assertThat(renewal.organizationId(), is(organizationId));
            assertThat(renewal.intermediateId(), is(intermediate.getId()));
            assertThat(renewal.replacedId(), is(nullValue()));
            assertThat(renewal.issued().type(), is(CertificateType.OCSP_RESPONDER));
        }

        @Test
        void aRetiredIntermediate_stillGetsOne() {
            intermediate.setActive(false).setRetiredAt(NOW.minus(Duration.ofDays(1)));

            assertThat(lifecycle.ensureResponder(intermediate.getId(), NOW).isPresent(), is(true));
        }

        @Test
        void aRevokedIntermediate_stillGetsOne() {
            intermediate.setRevokedAt(NOW.minus(Duration.ofDays(1)))
                    .setRevocationReason(RevocationReason.KEY_COMPROMISE)
                    .setCompromisedAt(NOT_BEFORE);

            assertThat(lifecycle.ensureResponder(intermediate.getId(), NOW).isPresent(), is(true));
        }

        @Test
        void onlyAnExpiredResponder_countsAsNone() {
            responders.add(row(CertificateType.OCSP_RESPONDER, NOW.minus(Duration.ofDays(100)),
                    NOW.minusSeconds(1)));

            final var renewal = lifecycle.ensureResponder(intermediate.getId(), NOW).orElseThrow();

            assertThat(renewal.replacedId(), is(nullValue()));
            verify(certificateRepository, never()).retire(any(), any());
        }

        @Test
        void onlyARetiredResponder_countsAsNone() {
            responders.add(row(CertificateType.OCSP_RESPONDER, NOW, NOW.plus(Duration.ofDays(90))).setActive(false));

            assertThat(lifecycle.ensureResponder(intermediate.getId(), NOW).orElseThrow().replacedId(),
                    is(nullValue()));
        }
    }

    @Nested
    class WhenNothingIsDone {

        @Test
        void anUnknownId_doesNothing() {
            assertThat(lifecycle.ensureResponder(UUID.randomUUID(), NOW).isPresent(), is(false));
            verify(ocspResponderIssuer, never()).issue(any(), any());
        }

        @Test
        void aLeafOrRoot_getsNone() {
            final var leaf = row(CertificateType.LEAF, NOT_BEFORE, NOT_AFTER);
            given(certificateRepository.findById(leaf.getId())).willReturn(Optional.of(leaf));

            assertThat(lifecycle.ensureResponder(leaf.getId(), NOW).isPresent(), is(false));
            verify(ocspResponderIssuer, never()).issue(any(), any());
        }

        @Test
        void oneSecondAfterTheIntermediateExpires_getsNone() {
            assertThat(lifecycle.ensureResponder(intermediate.getId(), NOT_AFTER.plusSeconds(1)).isPresent(),
                    is(false));
            verify(ocspResponderIssuer, never()).issue(any(), any());
        }

        @Test
        void oneSecondBeforeTheIntermediateStarts_getsNone() {
            assertThat(lifecycle.ensureResponder(intermediate.getId(), NOT_BEFORE.minusSeconds(1)).isPresent(),
                    is(false));
        }

        @Test
        void aResponderWithMoreThanThirtyDaysLeft_isKept() {
            responders.add(row(CertificateType.OCSP_RESPONDER, NOW, NOW.plus(Duration.ofDays(30)).plusSeconds(1)));

            assertThat(lifecycle.ensureResponder(intermediate.getId(), NOW).isPresent(), is(false));
            verify(ocspResponderIssuer, never()).issue(any(), any());
        }

        @Test
        void aResponderEndingWithTheIntermediate_isKeptNearItsExpiry() {
            final var intermediateNotAfter = NOW.plus(Duration.ofDays(10));
            intermediate.setNotAfter(intermediateNotAfter);
            responders.add(row(CertificateType.OCSP_RESPONDER, NOW.minus(Duration.ofDays(60)), intermediateNotAfter));

            assertThat(lifecycle.ensureResponder(intermediate.getId(), NOW).isPresent(), is(false));
            verify(certificateRepository, never()).retire(any(), any());
        }

        @Test
        void whenAnotherServerRetiredTheResponderFirst_issuesNothing() {
            final var expiring = row(CertificateType.OCSP_RESPONDER, NOW.minus(Duration.ofDays(70)),
                    NOW.plus(Duration.ofDays(20)));
            responders.add(expiring);
            given(certificateRepository.retire(expiring.getId(), NOW)).willReturn(0);

            assertThat(lifecycle.ensureResponder(intermediate.getId(), NOW).isPresent(), is(false));
            verify(ocspResponderIssuer, never()).issue(any(), any());
        }
    }

    @Nested
    class Replacing {

        @Test
        void exactlyThirtyDaysBeforeItExpires_retiresItAndIssuesTheNextOne() {
            final var expiring = row(CertificateType.OCSP_RESPONDER, NOW.minus(Duration.ofDays(60)),
                    NOW.plus(Duration.ofDays(30)));
            responders.add(expiring);

            final var renewal = lifecycle.ensureResponder(intermediate.getId(), NOW).orElseThrow();

            final var order = inOrder(certificateRepository, ocspResponderIssuer);
            order.verify(certificateRepository).retire(expiring.getId(), NOW);
            order.verify(ocspResponderIssuer).issue(intermediate, NOW);
            assertThat(renewal.replacedId(), is(expiring.getId()));
        }

        @Test
        void keepsTheLongestUsableResponderAsTheCurrentOne() {
            final var longer = row(CertificateType.OCSP_RESPONDER, NOW.minus(Duration.ofDays(10)),
                    NOW.plus(Duration.ofDays(80)));
            final var shorter = row(CertificateType.OCSP_RESPONDER, NOW.minus(Duration.ofDays(70)),
                    NOW.plus(Duration.ofDays(20)));
            responders.add(longer);
            responders.add(shorter);

            assertThat(lifecycle.ensureResponder(intermediate.getId(), NOW).isPresent(), is(false));
        }
    }

    private Certificate row(CertificateType certificateType, Instant notBefore, Instant notAfter) {
        return new Certificate()
                .setId(UUID.randomUUID())
                .setOrganizationId(organizationId)
                .setCertificateType(certificateType)
                .setSubjectDn("CN=Test")
                .setIssuerName("CN=Issuer")
                .setSerialNumber(Long.toHexString(System.nanoTime()))
                .setPublicKeyPem("public key")
                .setCertificatePem("certificate")
                .setNotBefore(notBefore)
                .setNotAfter(notAfter)
                .setActive(true)
                .setCreatedAt(notBefore);
    }
}
