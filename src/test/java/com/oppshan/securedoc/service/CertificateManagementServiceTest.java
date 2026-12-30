package com.oppshan.securedoc.service;

import com.oppshan.securedoc.exception.BusinessException;
import com.oppshan.securedoc.exception.MessageCode;
import com.oppshan.securedoc.model.Organization;
import com.oppshan.securedoc.pki.api.CertificateStatus;
import com.oppshan.securedoc.pki.api.CertificateSummary;
import com.oppshan.securedoc.pki.api.CertificateType;
import com.oppshan.securedoc.pki.api.PkiAdministration;
import com.oppshan.securedoc.pki.api.PkiException;
import com.oppshan.securedoc.pki.api.PkiStatus;
import com.oppshan.securedoc.repository.OrganizationRepository;
import org.jboss.logging.Logger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.sameInstance;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;

@ExtendWith(MockitoExtension.class)
class CertificateManagementServiceTest {

    @Mock
    private PkiAdministration pkiAdministration;

    @Mock
    private OrganizationRepository organizationRepository;

    @Mock
    private Logger logger;

    private CertificateManagementService service;
    private UUID organizationId;

    @BeforeEach
    void setUp() {
        service = new CertificateManagementService(pkiAdministration, organizationRepository, logger);
        organizationId = UUID.randomUUID();
    }

    static Stream<Arguments> mappedRefusals() {
        return Stream.of(
                Arguments.of(PkiException.Code.ROOT_NOT_CONFIGURED, MessageCode.SIGNING_ROOT_NOT_CONFIGURED),
                Arguments.of(PkiException.Code.ALREADY_SET_UP, MessageCode.SIGNING_ALREADY_SET_UP));
    }

    @Test
    void getStatus_returnsPkiStatus() {
        final var status = new PkiStatus(null, null);
        given(pkiAdministration.status(organizationId)).willReturn(status);

        assertThat(service.getStatus(organizationId), is(sameInstance(status)));
    }

    @Test
    void getIntermediates_returnsTheOrganizationsIntermediates() {
        final var intermediates = List.of(summary(), summary());
        given(pkiAdministration.intermediates(organizationId)).willReturn(intermediates);

        assertThat(service.getIntermediates(organizationId), is(intermediates));
    }

    @Test
    void setUpSigning_passesOrganizationName() {
        givenOrganization("Barangay Mabuhay");
        final var intermediate = summary();
        given(pkiAdministration.setUp(organizationId, "Barangay Mabuhay")).willReturn(intermediate);

        assertThat(service.setUpSigning(organizationId), is(sameInstance(intermediate)));
    }

    @Test
    void setUpSigning_refusesUnknownOrganization() {
        given(organizationRepository.findById(organizationId)).willReturn(Optional.empty());

        final var exception = assertThrows(BusinessException.class, () -> service.setUpSigning(organizationId));

        assertThat(exception.getMessageCode(), is(MessageCode.TEMPLATE_UNKNOWN_ORGANIZATION));
        then(pkiAdministration).shouldHaveNoInteractions();
    }

    @ParameterizedTest
    @MethodSource("mappedRefusals")
    void setUpSigning_mapsPkiRefusal(PkiException.Code pkiCode, MessageCode messageCode) {
        givenOrganization("Barangay Mabuhay");
        final var refusal = new PkiException(pkiCode, "refused");
        given(pkiAdministration.setUp(any(), any())).willThrow(refusal);

        final var exception = assertThrows(BusinessException.class, () -> service.setUpSigning(organizationId));

        assertThat(exception.getMessageCode(), is(messageCode));
        assertThat(exception.getCause(), is(sameInstance(refusal)));
    }

    @ParameterizedTest
    @EnumSource(value = PkiException.Code.class, names = {"NOT_SET_UP", "INTERMEDIATE_UNUSABLE", "UNKNOWN_CERTIFICATE"})
    void setUpSigning_rethrowsUnmappedPkiFailure(PkiException.Code pkiCode) {
        givenOrganization("Barangay Mabuhay");
        final var failure = new PkiException(pkiCode, "unexpected here");
        given(pkiAdministration.setUp(any(), any())).willThrow(failure);

        final var thrown = assertThrows(PkiException.class, () -> service.setUpSigning(organizationId));

        assertThat(thrown, is(sameInstance(failure)));
    }

    @Test
    void setUpSigning_letsUnexpectedFailureThrough() {
        givenOrganization("Barangay Mabuhay");
        final var failure = new IllegalStateException("key store unavailable");
        given(pkiAdministration.setUp(any(), any())).willThrow(failure);

        final var thrown = assertThrows(IllegalStateException.class, () -> service.setUpSigning(organizationId));

        assertThat(thrown, is(sameInstance(failure)));
    }

    private void givenOrganization(String name) {
        given(organizationRepository.findById(organizationId))
                .willReturn(Optional.of(new Organization().setName(name)));
    }

    private static CertificateSummary summary() {
        return new CertificateSummary(UUID.randomUUID(), CertificateType.INTERMEDIATE, "CN=x", "ab",
                Instant.now(), Instant.now().plusSeconds(60), CertificateStatus.VALID);
    }
}
