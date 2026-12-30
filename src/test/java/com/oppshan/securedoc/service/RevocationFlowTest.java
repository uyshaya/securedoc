package com.oppshan.securedoc.service;

import com.oppshan.securedoc.dto.CompromiseReportCreate;
import com.oppshan.securedoc.dto.DocumentRevocationCreate;
import com.oppshan.securedoc.dto.DocumentVerificationView.Result;
import com.oppshan.securedoc.dto.RequestCreate;
import com.oppshan.securedoc.exception.BusinessException;
import com.oppshan.securedoc.exception.MessageCode;
import com.oppshan.securedoc.model.AuditLog;
import com.oppshan.securedoc.model.Document;
import com.oppshan.securedoc.model.DocumentTemplate;
import com.oppshan.securedoc.model.Organization;
import com.oppshan.securedoc.model.Staff;
import com.oppshan.securedoc.pki.api.PkiAdministration;
import com.oppshan.securedoc.pki.api.RevocationReason;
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
import java.util.UUID;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;

/**
 * Revocation end to end against MySQL: documents approved through the real
 * signing flow (rendering mocked, so LibreOffice isn't needed), revoked
 * through {@link RevocationService}, then checked the way the verifier
 * portal checks them.
 */
@QuarkusTest
class RevocationFlowTest {

    private static final String OWNER_IP = "203.0.113.7";

    @Inject
    RevocationService revocationService;

    @Inject
    VerificationService verificationService;

    @Inject
    DocumentService documentService;

    @Inject
    RequestService requestService;

    @Inject
    PkiAdministration pkiAdministration;

    @Inject
    EntityManager entityManager;

    @InjectMock
    DocumentGenerationService generationService;

    @InjectMock
    MailService mailService;

    private Seeded seeded;

    @BeforeEach
    void setUpSigning() throws IOException {
        final var renderedPdf = blankPdf();
        given(generationService.generate(any(), any(Instant.class))).willReturn(renderedPdf);
        seeded = QuarkusTransaction.requiringNew().call(this::seedOrganization);
        pkiAdministration.setUp(seeded.organizationId(), seeded.organizationName());
    }

    @Test
    void revokeDocument_revokesThatDocumentAloneAndRecordsWhoDidIt() {
        final var revokedDocument = issue();
        final var otherDocument = issue();

        final var revoked = revocationService.revokeDocument(documentRevocation(revokedDocument.referenceNumber()));

        assertThat(revoked.isRevoked(), is(true));
        assertThat(verifiedResult(revokedDocument), is(Result.REVOKED));
        assertThat(verifiedResult(otherDocument), is(Result.VALID));
        final var revokedList = revocationService.revokedCertificates(seeded.organizationId());
        assertThat(revokedList.stream().map(row -> row.getCertificateId()).toList(),
                contains(revokedDocument.leafId()));
        assertThat(revokedList.get(0).getDocumentReference(), is(revokedDocument.referenceNumber()));
        assertThat(revokedList.get(0).getReason(), is(RevocationReason.PRIVILEGE_WITHDRAWN));
        assertThat(revokedList.get(0).getRevokedBy(), is("Owning Official"));
        final var auditLog = auditEntryFor(revokedDocument.leafId());
        assertThat(auditLog.getOrganizationId(), is(seeded.organizationId()));
        assertThat(auditLog.getActorId(), is(seeded.ownerId()));
        assertThat(auditLog.getActorRole(), is(AuditLog.ActorRole.OWNER));
        assertThat(auditLog.getIpAddress(), is(OWNER_IP));
        assertThat(auditLog.getCreatedAt(), is(not(nullValue())));
    }

    @Test
    void revokeDocument_refusesASecondRevocation() {
        final var document = issue();
        revocationService.revokeDocument(documentRevocation(document.referenceNumber()));

        final var exception = assertThrows(BusinessException.class,
                () -> revocationService.revokeDocument(documentRevocation(document.referenceNumber())));

        assertThat(exception.getMessageCode(), is(MessageCode.REVOCATION_ALREADY_REVOKED));
    }

    @Test
    void reportCompromise_revokesOnlyDocumentsSignedFromTheCompromiseOn() throws InterruptedException {
        final var earlierDocument = issue();
        waitForTheNextSecond(earlierDocument.signedAt());
        final var laterDocument = issue();

        revocationService.reportCompromise(new CompromiseReportCreate()
                .setOrganizationId(seeded.organizationId())
                .setCompromisedAt(laterDocument.signedAt())
                .setNote("Signing laptop stolen")
                .setActorId(seeded.ownerId())
                .setActorRole(Staff.Role.OWNER)
                .setIpAddress(OWNER_IP));

        assertThat(verifiedResult(earlierDocument), is(Result.VALID));
        assertThat(verifiedResult(laterDocument), is(Result.REVOKED));
        assertThat(pkiAdministration.status(seeded.organizationId()).isSetUp(), is(false));
        final var revokedList = revocationService.revokedCertificates(seeded.organizationId());
        assertThat(revokedList.get(0).isIssuingCertificate(), is(true));
        assertThat(revokedList.get(0).getCompromisedAt(), is(laterDocument.signedAt()));
    }

    @Test
    void reportCompromise_thenSettingUpAgainLetsApproveWork() {
        issue();
        revocationService.reportCompromise(new CompromiseReportCreate()
                .setOrganizationId(seeded.organizationId())
                .setCompromisedAt(Instant.now().truncatedTo(ChronoUnit.SECONDS))
                .setActorId(seeded.ownerId())
                .setActorRole(Staff.Role.OWNER));

        pkiAdministration.setUp(seeded.organizationId(), seeded.organizationName());
        final var reissued = issue();

        assertThat(verifiedResult(reissued), is(Result.VALID));
    }

    private Result verifiedResult(Issued issued) {
        return verificationService.verifyByReference(issued.referenceNumber()).orElseThrow().getResult();
    }

    private DocumentRevocationCreate documentRevocation(String referenceNumber) {
        return new DocumentRevocationCreate()
                .setOrganizationId(seeded.organizationId())
                .setReferenceNumber(referenceNumber)
                .setNote("Issued in error")
                .setActorId(seeded.ownerId())
                .setActorRole(Staff.Role.OWNER)
                .setIpAddress(OWNER_IP);
    }

    private AuditLog auditEntryFor(UUID certificateId) {
        return QuarkusTransaction.requiringNew().call(() -> entityManager
                .createQuery("FROM AuditLog WHERE entityId = :entityId", AuditLog.class)
                .setParameter("entityId", certificateId)
                .getSingleResult());
    }

    /**
     * Signing times are whole seconds; the next document must be signed in
     * a later one.
     */
    private static void waitForTheNextSecond(Instant signedAt) throws InterruptedException {
        while (!Instant.now().truncatedTo(ChronoUnit.SECONDS).isAfter(signedAt)) {
            Thread.sleep(50);
        }
    }

    /**
     * Submits a request and approves it through the real signing flow.
     */
    private Issued issue() {
        final var submitted = QuarkusTransaction.requiringNew().call(() -> requestService.submitRequest(
                new RequestCreate()
                        .setOrganizationId(seeded.organizationId())
                        .setTemplateId(seeded.templateId())
                        .setEmail("revocation-resident+" + System.nanoTime() + "@example.test")
                        .setFirstName("Test")
                        .setLastName("Resident")
                        .setSex("F")
                        .setDateOfBirth(LocalDate.of(1990, 1, 1))
                        .setStreet("Mabini St.")
                        .setIdImageData(new byte[]{1, 2, 3, 4})
                        .setPurpose("employment")));
        documentService.issueForRequest(submitted.getId(), seeded.organizationId(), seeded.ownerId());
        return QuarkusTransaction.requiringNew().call(() -> {
            final var document = entityManager
                    .createQuery("FROM Document WHERE request.id = :requestId", Document.class)
                    .setParameter("requestId", submitted.getId())
                    .getSingleResult();
            return new Issued(submitted.getReferenceNumber(), document.getCertificateId(), document.getSignedAt());
        });
    }

    private Seeded seedOrganization() {
        final var organization = new Organization()
                .setType(Organization.Type.BARANGAY)
                .setName("Revocation Flow Barangay " + System.nanoTime())
                .setCode("RFB-" + System.nanoTime())
                .setActive(true);
        entityManager.persist(organization);

        final var template = new DocumentTemplate()
                .setOrganization(organization)
                .setDocType(DocumentTemplate.DocType.BARANGAY_CLEARANCE)
                .setName("Barangay Clearance " + System.nanoTime())
                .setTemplateData("template placeholder".getBytes(StandardCharsets.UTF_8))
                .setMimeType(DocumentGenerationService.MIME_DOCX)
                .setActive(true);
        entityManager.persist(template);

        final var owner = new Staff()
                .setOrganization(organization)
                .setFirstName("Owning")
                .setLastName("Official")
                .setEmail("revocation-owner+" + System.nanoTime() + "@example.test")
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

    private record Seeded(UUID organizationId, String organizationName, UUID templateId, UUID ownerId) {
    }

    private record Issued(String referenceNumber, UUID leafId, Instant signedAt) {
    }
}
