package com.oppshan.securedoc.pki.internal;

import com.oppshan.securedoc.dto.DocumentVerificationView.Result;
import com.oppshan.securedoc.dto.RequestCreate;
import com.oppshan.securedoc.exception.BusinessException;
import com.oppshan.securedoc.exception.MessageCode;
import com.oppshan.securedoc.model.AuditLog;
import com.oppshan.securedoc.model.Document;
import com.oppshan.securedoc.model.DocumentTemplate;
import com.oppshan.securedoc.model.Organization;
import com.oppshan.securedoc.model.Staff;
import com.oppshan.securedoc.pki.api.CertificateStatus;
import com.oppshan.securedoc.pki.api.CertificateType;
import com.oppshan.securedoc.pki.api.PkiAdministration;
import com.oppshan.securedoc.service.DocumentGenerationService;
import com.oppshan.securedoc.service.DocumentService;
import com.oppshan.securedoc.service.MailService;
import com.oppshan.securedoc.service.RequestService;
import com.oppshan.securedoc.service.SigningCertificateRenewalJob;
import com.oppshan.securedoc.service.VerificationService;
import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.test.InjectMock;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.notNullValue;
import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;

/**
 * Automatic renewal end to end against MySQL: an organization whose signing
 * certificate expires within 60 days, documents approved through the real
 * signing flow (rendering mocked), the daily job run, and the documents
 * checked the way the verifier portal checks them.
 */
@QuarkusTest
class IntermediateRenewalFlowTest {

    @Inject
    SigningCertificateRenewalJob renewalJob;

    @Inject
    PkiAdministration pkiAdministration;

    @Inject
    PlatformRoot platformRoot;

    @Inject
    CertificateAuthority certificateAuthority;

    @Inject
    CrlDistributionPoints crlDistributionPoints;

    @Inject
    CertificateRepository certificateRepository;

    @Inject
    AsymmetricKeyRepository asymmetricKeyRepository;

    @Inject
    SymmetricKeyRepository symmetricKeyRepository;

    @Inject
    KeyVault keyVault;

    @Inject
    DocumentService documentService;

    @Inject
    RequestService requestService;

    @Inject
    VerificationService verificationService;

    @Inject
    EntityManager entityManager;

    @InjectMock
    DocumentGenerationService generationService;

    @InjectMock
    MailService mailService;

    private Seeded seeded;

    @BeforeEach
    void seed() throws IOException {
        final var renderedPdf = blankPdf();
        given(generationService.generate(any(), any(Instant.class))).willReturn(renderedPdf);
        seeded = QuarkusTransaction.requiringNew().call(this::seedOrganization);
    }

    @Test
    void renewalJob_replacesAnExpiringCertificateAndOldDocumentsStayValid() {
        final var expiring = insertIntermediate(Instant.now().minus(1, ChronoUnit.DAYS),
                Instant.now().plus(30, ChronoUnit.DAYS));
        final var signedBefore = issue();

        renewalJob.run(Instant.now());

        final var status = pkiAdministration.status(seeded.organizationId());
        final var successorId = status.intermediate().id();
        assertThat(successorId, is(not(expiring.getId())));
        final var intermediates = pkiAdministration.intermediates(seeded.organizationId());
        assertThat(intermediates.stream().map(summary -> summary.id()).toList(),
                contains(successorId, expiring.getId()));
        assertThat(intermediates.get(1).status(), is(CertificateStatus.RETIRED));
        assertThat(intermediates.get(1).retiredAt(), is(not(nullValue())));
        final var renewed = auditEntries(AuditLog.ACTION_CERTIFICATE_RENEWED);
        assertThat(renewed.stream().map(AuditLog::getEntityId).toList(), contains(successorId));
        assertThat(renewed.getFirst().getActorRole(), is(AuditLog.ActorRole.SYSTEM));
        assertThat(renewed.getFirst().getActorId(), is(nullValue()));

        final var signedAfter = issue();

        assertThat(issuerOf(signedAfter), is(successorId));
        assertThat(issuerOf(signedBefore), is(expiring.getId()));
        assertThat(verifiedResult(signedBefore), is(Result.VALID));
        assertThat(verifiedResult(signedAfter), is(Result.VALID));
    }

    @Test
    void renewalJob_secondRunRenewsNothingMore() {
        insertIntermediate(Instant.now().minus(1, ChronoUnit.DAYS), Instant.now().plus(30, ChronoUnit.DAYS));
        renewalJob.run(Instant.now());

        renewalJob.run(Instant.now());

        assertThat(auditEntries(AuditLog.ACTION_CERTIFICATE_RENEWED).size(), is(1));
        assertThat(pkiAdministration.intermediates(seeded.organizationId()).size(), is(2));
    }

    @Test
    void renewalJob_deletesTheRetiredKeyOnceExpiredAndItsDocumentsStayValid() {
        final var expiring = insertIntermediate(Instant.now().minus(1, ChronoUnit.DAYS),
                Instant.now().plus(30, ChronoUnit.DAYS));
        final var signedBefore = issue();
        renewalJob.run(Instant.now());
        final var successorId = pkiAdministration.status(seeded.organizationId()).intermediate().id();
        final var symmetricKeyId = inTransaction(() ->
                asymmetricKeyRepository.findById(expiring.getId()).orElseThrow().getSymmetricKeyId());

        renewalJob.run(expiring.getNotAfter().plusSeconds(1));

        assertThat(inTransaction(() -> asymmetricKeyRepository.findById(expiring.getId()).isPresent()), is(false));
        assertThat(inTransaction(() -> symmetricKeyRepository.findById(symmetricKeyId).isPresent()), is(false));
        assertThat(inTransaction(() -> certificateRepository.findById(expiring.getId()).isPresent()), is(true));
        final var expiringResponderIds = inTransaction(() -> certificateRepository
                .listByIssuerCertificateIdAndType(expiring.getId(), CertificateType.OCSP_RESPONDER)).stream()
                .map(Certificate::getId)
                .toList();
        assertThat(expiringResponderIds.size(), is(1));
        final var destroyed = auditEntries(AuditLog.ACTION_CERTIFICATE_KEY_DESTROYED);
        assertThat(destroyed.stream().map(AuditLog::getEntityId).toList(),
                contains(expiring.getId(), expiringResponderIds.getFirst()));
        assertThat(destroyed.getFirst().getActorRole(), is(AuditLog.ActorRole.SYSTEM));
        assertThat(verifiedResult(signedBefore), is(Result.VALID));
        assertThat(inTransaction(() -> keyVault.loadPrivateKey(successorId)), is(notNullValue()));
        assertThat(platformRoot.requireSigningRoot().privateKey(), is(notNullValue()));
    }

    @Test
    void approve_withOnlyAnExpiredCertificate_asksForSigningToBeSetUp() {
        insertIntermediate(Instant.now().minus(30, ChronoUnit.DAYS), Instant.now().minus(1, ChronoUnit.DAYS));

        final var exception = assertThrows(BusinessException.class, this::issue);

        assertThat(exception.getMessageCode(), is(MessageCode.SIGNING_NOT_SET_UP));
    }

    /**
     * An intermediate for the seeded organization, signed by the real root,
     * with its key stored: what setup leaves, but with chosen validity.
     */
    private Certificate insertIntermediate(Instant notBefore, Instant notAfter) {
        final var root = platformRoot.requireSigningRoot();
        final var keyPair = certificateAuthority.generateKeyPair();
        final var wholeNotBefore = notBefore.truncatedTo(ChronoUnit.SECONDS);
        final var certificate = certificateAuthority.issueIntermediate(keyPair.getPublic(),
                SubjectNames.intermediate(seeded.organizationName(), 2026), root.privateKey(), root.certificate(),
                wholeNotBefore, notAfter.truncatedTo(ChronoUnit.SECONDS),
                crlDistributionPoints.forIssuer(root.row().getId()));
        return inTransaction(() -> {
            final var row = certificateRepository.insert(Certificate.issued(seeded.organizationId(),
                    CertificateType.INTERMEDIATE, certificate, root.row().getId(), Instant.now()));
            keyVault.storePrivateKey(row.getId(), keyPair.getPrivate(), Instant.now());
            return row;
        });
    }

    private Result verifiedResult(Issued issued) {
        return verificationService.verifyByReference(issued.referenceNumber()).orElseThrow().getResult();
    }

    private UUID issuerOf(Issued issued) {
        return inTransaction(() -> certificateRepository.findById(issued.leafId()).orElseThrow()
                .getIssuerCertificateId());
    }

    private List<AuditLog> auditEntries(String action) {
        return inTransaction(() -> entityManager
                .createQuery("FROM AuditLog WHERE organizationId = :organizationId AND action = :action",
                        AuditLog.class)
                .setParameter("organizationId", seeded.organizationId())
                .setParameter("action", action)
                .getResultList());
    }

    /**
     * Submits a request and approves it through the real signing flow.
     */
    private Issued issue() {
        final var submitted = inTransaction(() -> requestService.submitRequest(new RequestCreate()
                .setOrganizationId(seeded.organizationId())
                .setTemplateId(seeded.templateId())
                .setEmail("renewal-resident+" + System.nanoTime() + "@example.test")
                .setFirstName("Test")
                .setLastName("Resident")
                .setSex("F")
                .setDateOfBirth(LocalDate.of(1990, 1, 1))
                .setStreet("Mabini St.")
                .setIdImageData(new byte[]{1, 2, 3, 4})
                .setPurpose("employment")));
        documentService.issueForRequest(submitted.getId(), seeded.organizationId(), seeded.ownerId());
        return inTransaction(() -> {
            final var document = entityManager
                    .createQuery("FROM Document WHERE request.id = :requestId", Document.class)
                    .setParameter("requestId", submitted.getId())
                    .getSingleResult();
            return new Issued(submitted.getReferenceNumber(), document.getCertificateId());
        });
    }

    private Seeded seedOrganization() {
        final var organization = new Organization()
                .setType(Organization.Type.BARANGAY)
                .setName("Renewal Flow Barangay " + System.nanoTime())
                .setCode("RNF-" + System.nanoTime())
                .setActive(true);
        entityManager.persist(organization);

        final var template = new DocumentTemplate()
                .setOrganization(organization)
                .setDocType(DocumentTemplate.DocType.BARANGAY_CLEARANCE)
                .setName("Barangay Clearance " + System.nanoTime())
                .setTemplateData("template placeholder".getBytes(StandardCharsets.UTF_8))
                .setMimeType("application/vnd.openxmlformats-officedocument.wordprocessingml.document")
                .setActive(true);
        entityManager.persist(template);

        final var owner = new Staff()
                .setOrganization(organization)
                .setFirstName("Renewing")
                .setLastName("Official")
                .setEmail("renewal-owner+" + System.nanoTime() + "@example.test")
                .setPasswordHash("$2a$10$placeholderhashvaluefortestsxxxxxxxxxxxxxxxxxxxxxxx")
                .setRole(Staff.Role.OWNER)
                .setActive(true);
        entityManager.persist(owner);
        entityManager.flush();
        return new Seeded(organization.getId(), organization.getName(), template.getId(), owner.getId());
    }

    private static byte[] blankPdf() throws IOException {
        try (final var document = new PDDocument()) {
            document.addPage(new PDPage(PDRectangle.A4));
            final var output = new ByteArrayOutputStream();
            document.save(output);
            return output.toByteArray();
        }
    }

    private static <T> T inTransaction(Callable<T> work) {
        return QuarkusTransaction.requiringNew().call(work);
    }

    private record Seeded(UUID organizationId, String organizationName, UUID templateId, UUID ownerId) {
    }

    private record Issued(String referenceNumber, UUID leafId) {
    }
}
