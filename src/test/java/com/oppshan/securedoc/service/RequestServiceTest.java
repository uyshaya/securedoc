package com.oppshan.securedoc.service;

import com.oppshan.securedoc.dto.RequestCreate;
import com.oppshan.securedoc.dto.RequestDetailView;
import com.oppshan.securedoc.exception.BusinessException;
import com.oppshan.securedoc.exception.MessageCode;
import com.oppshan.securedoc.model.DocumentTemplate;
import com.oppshan.securedoc.model.Organization;
import com.oppshan.securedoc.model.Request;
import com.oppshan.securedoc.model.ResidentOtp;
import com.oppshan.securedoc.model.Staff;
import com.oppshan.securedoc.repository.OrganizationRepository;
import com.oppshan.securedoc.repository.ResidentOtpRepository;
import io.quarkus.test.InjectMock;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.transaction.Transactional;
import jakarta.validation.ConstraintViolationException;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.notNullValue;
import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.then;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;

@QuarkusTest
class RequestServiceTest {

    @Inject
    RequestService requestService;

    @Inject
    OrganizationRepository organizationRepository;

    @Inject
    ResidentOtpRepository residentOtpRepository;

    @Inject
    EntityManager entityManager;

    @InjectMock
    MailService mailService;

    @Test
    @Transactional
    void shouldIssueEmailOtpAndPersistRow() {
        final var email = "issue.otp+" + System.nanoTime() + "@example.test";

        requestService.issueEmailOtp(email);
        entityManager.flush();

        final var fresh = residentOtpRepository.findLatestUnused(email);
        assertThat(fresh.isPresent(), is(true));
        assertThat(fresh.orElseThrow().getOtpCode().length(), is(6));
        assertThat(fresh.orElseThrow().isUsed(), is(false));

        then(mailService).should(atLeastOnce()).sendResidentOtp(anyString(), anyString());
    }

    @Test
    @Transactional
    void shouldVerifyEmailOtpWhenCodeMatchesAndUnused() {
        final var email = "verify.ok+" + System.nanoTime() + "@example.test";
        final var code = "654321";
        final var otp = persistOtp(email, code,
                Instant.now().plus(5, ChronoUnit.MINUTES).truncatedTo(ChronoUnit.SECONDS));
        entityManager.flush();

        final var ok = requestService.verifyEmailOtp(email, code);
        entityManager.flush();
        entityManager.refresh(otp);

        assertThat(ok, is(true));
        assertThat(otp.isUsed(), is(true));
    }

    @Test
    @Transactional
    void shouldNotVerifyEmailOtpWhenCodeIsWrong() {
        final var email = "verify.no+" + System.nanoTime() + "@example.test";
        persistOtp(email, "111111",
                Instant.now().plus(5, ChronoUnit.MINUTES).truncatedTo(ChronoUnit.SECONDS));
        entityManager.flush();

        final var ok = requestService.verifyEmailOtp(email, "999999");

        assertThat(ok, is(false));
    }

    @Test
    @Transactional
    void shouldSubmitRequestPersistingRequesterAndRequest() {
        final var organization = seedOrganization("REQ-SUB-");
        final var template = seedTemplate(organization);
        entityManager.flush();

        final var form = newRequestCreate(organization.getId(), template.getId(),
                "submit+" + System.nanoTime() + "@example.test");

        final var view = requestService.submitRequest(form);
        entityManager.flush();

        assertThat(view.getId(), is(notNullValue()));
        assertThat(view.getReferenceNumber(), is(notNullValue()));
        // The reference is server-generated; UUID.toString() length is 36.
        assertThat(view.getReferenceNumber().length(), is(36));
    }

    @Test
    @Transactional
    void shouldPersistTrimmedStreetAddressAndExposeItOnDetail() {
        final var organization = seedOrganization("REQ-ADDR-");
        final var template = seedTemplate(organization);
        entityManager.flush();

        final var form = newRequestCreate(organization.getId(), template.getId(),
                "address+" + System.nanoTime() + "@example.test")
                .setHouseNumber(" 12 ")
                .setBuilding("  ")
                .setStreet("Mabini St.")
                .setPurok("Purok 4");

        final var view = requestService.submitRequest(form);
        entityManager.flush();

        final var detail = requestService.getDetail(view.getId(), organization.getId()).orElseThrow();
        assertThat(detail.getHouseNumber(), is("12"));
        assertThat(detail.getBuilding(), is(nullValue()));
        assertThat(detail.getStreetAddress(), is("12 Mabini St., Purok 4"));
    }

    @Test
    void shouldRejectSubmissionWithoutStreetOrPurok() {
        final var form = newRequestCreate(UUID.randomUUID(), UUID.randomUUID(),
                "no.address+" + System.nanoTime() + "@example.test")
                .setStreet(null)
                .setHouseNumber("12");

        assertThrows(ConstraintViolationException.class, () -> requestService.submitRequest(form));
    }

    @Test
    @Transactional
    void shouldGenerateUniqueReferenceNumberPerSubmission() {
        final var organization = seedOrganization("REQ-UQ-");
        final var template = seedTemplate(organization);
        entityManager.flush();

        final var emailA = "uniq.a+" + System.nanoTime() + "@example.test";
        final var emailB = "uniq.b+" + System.nanoTime() + "@example.test";

        final var viewA = requestService.submitRequest(newRequestCreate(
                organization.getId(), template.getId(), emailA));
        final var viewB = requestService.submitRequest(newRequestCreate(
                organization.getId(), template.getId(), emailB));
        entityManager.flush();

        assertThat(viewA.getReferenceNumber(), is(not(viewB.getReferenceNumber())));
    }

    @Test
    @Transactional
    void shouldRaiseUnknownOrganizationWhenSubmittingWithMissingOrg() {
        final var organization = seedOrganization("REQ-NOORG-");
        final var template = seedTemplate(organization);
        entityManager.flush();

        final var form = newRequestCreate(UUID.randomUUID(), template.getId(),
                "noorg+" + System.nanoTime() + "@example.test");

        final var raised = assertThrows(BusinessException.class,
                () -> requestService.submitRequest(form));

        assertThat(raised.getMessageCode(), is(MessageCode.TEMPLATE_UNKNOWN_ORGANIZATION));
    }

    @Test
    @Transactional
    void shouldRaiseUnknownTemplateWhenSubmittingWithMissingTemplate() {
        final var organization = seedOrganization("REQ-NOTPL-");
        entityManager.flush();

        final var form = newRequestCreate(organization.getId(), UUID.randomUUID(),
                "notpl+" + System.nanoTime() + "@example.test");

        final var raised = assertThrows(BusinessException.class,
                () -> requestService.submitRequest(form));

        // unknownTemplate shares the TEMPLATE_UNKNOWN_ORGANIZATION code today
        // (see BusinessException.unknownTemplate -- callers will split later).
        assertThat(raised.getMessageCode(), is(MessageCode.TEMPLATE_UNKNOWN_ORGANIZATION));
    }

    @Test
    @Transactional
    void shouldLookupByReferenceWhenReferenceExists() {
        final var organization = seedOrganization("REQ-LK-");
        final var template = seedTemplate(organization);
        entityManager.flush();

        final var submitted = requestService.submitRequest(newRequestCreate(
                organization.getId(), template.getId(),
                "lookup+" + System.nanoTime() + "@example.test"));
        entityManager.flush();

        final var hit = requestService.lookupByReference(submitted.getReferenceNumber());

        assertThat(hit.isPresent(), is(true));
        assertThat(hit.orElseThrow().getReferenceNumber(), is(submitted.getReferenceNumber()));
    }

    @Test
    @Transactional
    void shouldReturnEmptyFromLookupByReferenceWhenReferenceMissing() {
        final var miss = requestService.lookupByReference("no-such-reference-" + System.nanoTime());

        assertThat(miss.isEmpty(), is(true));
    }

    @Test
    @Transactional
    void shouldReturnEmptyFromLookupByReferenceWhenReferenceIsBlank() {
        assertThat(requestService.lookupByReference(null).isEmpty(), is(true));
        assertThat(requestService.lookupByReference("").isEmpty(), is(true));
        assertThat(requestService.lookupByReference("   ").isEmpty(), is(true));
    }

    @Test
    @Transactional
    void shouldListRequestsForOrganizationWithProjectedFields() {
        final var organization = seedOrganization("REQ-LST-");
        final var template = seedTemplate(organization);
        entityManager.flush();

        final var submittedA = requestService.submitRequest(newRequestCreate(
                organization.getId(), template.getId(),
                "list.a+" + System.nanoTime() + "@example.test"));
        final var submittedB = requestService.submitRequest(newRequestCreate(
                organization.getId(), template.getId(),
                "list.b+" + System.nanoTime() + "@example.test"));
        entityManager.flush();

        final var rows = requestService.listForOrganization(organization.getId());

        // Both submissions should appear; the projection populates the fields
        // the staff DataTable renders (name, doc, status, timestamps).
        assertThat(rows, containsInAnyOrder(
                rowWithReference(submittedA.getReferenceNumber()),
                rowWithReference(submittedB.getReferenceNumber())));
        for (final var row : rows) {
            assertThat(row.getId(), is(notNullValue()));
            assertThat(row.getFullName(), is("Test Resident"));
            assertThat(row.getDocumentName(), is(template.getName()));
            assertThat(row.getDocType(), is(DocumentTemplate.DocType.BARANGAY_CLEARANCE));
            // Fresh submissions land as PENDING (Request.status default).
            assertThat(row.getStatus().name(), is("PENDING"));
            assertThat(row.getCreatedAt(), is(notNullValue()));
        }
    }

    @Test
    @Transactional
    void shouldScopeListForOrganizationToTheGivenOrganization() {
        final var orgA = seedOrganization("REQ-SCP-A-");
        final var orgB = seedOrganization("REQ-SCP-B-");
        final var templateA = seedTemplate(orgA);
        final var templateB = seedTemplate(orgB);
        entityManager.flush();

        final var inA = requestService.submitRequest(newRequestCreate(
                orgA.getId(), templateA.getId(),
                "scope.a+" + System.nanoTime() + "@example.test"));
        requestService.submitRequest(newRequestCreate(
                orgB.getId(), templateB.getId(),
                "scope.b+" + System.nanoTime() + "@example.test"));
        entityManager.flush();

        final var rowsForA = requestService.listForOrganization(orgA.getId());

        assertThat(rowsForA, contains(rowWithReference(inA.getReferenceNumber())));
    }

    @Test
    void shouldReturnEmptyListForNullOrganizationId() {
        // Null orgId is the "no active organization in session" branch the
        // bean leans on -- the service must not throw or hit the repo.
        assertThat(requestService.listForOrganization(null), is(empty()));
    }

    @Test
    @Transactional
    void shouldRejectRequestPersistingNoteAndEmailingResident() {
        final var organization = seedOrganization("REQ-REJ-");
        final var template = seedTemplate(organization);
        final var staff = seedStaff(organization);
        final var submitted = requestService.submitRequest(newRequestCreate(
                organization.getId(), template.getId(),
                "reject+" + System.nanoTime() + "@example.test"));
        entityManager.flush();

        final var rejected = requestService.rejectRequest(
                submitted.getId(), organization.getId(), staff.getId(), "  Blurry ID photo, please re-upload.  ");
        entityManager.flush();
        entityManager.clear();

        assertThat(rejected, is(true));
        final var stored = entityManager.find(Request.class, submitted.getId());
        assertThat(stored.getStatus(), is(Request.Status.REJECTED));
        assertThat(stored.getRequestNote(), is("Blurry ID photo, please re-upload."));
        assertThat(stored.getProcessedBy().getId(), is(staff.getId()));

        final var mailedRequest = ArgumentCaptor.forClass(RequestDetailView.class);
        then(mailService).should().sendRequestRejected(
                mailedRequest.capture(), eq("Blurry ID photo, please re-upload."));
        assertThat(mailedRequest.getValue().getReferenceNumber(), is(submitted.getReferenceNumber()));
    }

    @Test
    void shouldRefuseRejectionWithBlankNote() {
        assertThrows(ConstraintViolationException.class, () -> requestService.rejectRequest(
                UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), "   "));
        assertThrows(ConstraintViolationException.class, () -> requestService.rejectRequest(
                UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), null));

        then(mailService).should(never()).sendRequestRejected(any(), any());
    }

    @Test
    @Transactional
    void shouldNotRejectRequestBelongingToAnotherOrganization() {
        final var owner = seedOrganization("REQ-REJ-OWN-");
        final var other = seedOrganization("REQ-REJ-OTH-");
        final var template = seedTemplate(owner);
        final var staff = seedStaff(other);
        final var submitted = requestService.submitRequest(newRequestCreate(
                owner.getId(), template.getId(),
                "reject.scope+" + System.nanoTime() + "@example.test"));
        entityManager.flush();

        final var rejected = requestService.rejectRequest(
                submitted.getId(), other.getId(), staff.getId(), "Not yours");
        entityManager.flush();
        entityManager.clear();

        assertThat(rejected, is(false));
        assertThat(entityManager.find(Request.class, submitted.getId()).getStatus(), is(Request.Status.PENDING));
        then(mailService).should(never()).sendRequestRejected(any(), any());
    }

    @Test
    @Transactional
    void shouldNotRejectRequestTwice() {
        final var organization = seedOrganization("REQ-REJ-2X-");
        final var template = seedTemplate(organization);
        final var staff = seedStaff(organization);
        final var submitted = requestService.submitRequest(newRequestCreate(
                organization.getId(), template.getId(),
                "reject.twice+" + System.nanoTime() + "@example.test"));
        entityManager.flush();

        requestService.rejectRequest(submitted.getId(), organization.getId(), staff.getId(), "First");
        entityManager.flush();
        final var second = requestService.rejectRequest(
                submitted.getId(), organization.getId(), staff.getId(), "Second");
        entityManager.flush();
        entityManager.clear();

        assertThat(second, is(false));
        assertThat(entityManager.find(Request.class, submitted.getId()).getRequestNote(), is("First"));
        then(mailService).should(times(1)).sendRequestRejected(any(), any());
    }

    @Test
    @Transactional
    void shouldKeepRejectionWhenNotificationEmailFails() {
        final var organization = seedOrganization("REQ-REJ-MF-");
        final var template = seedTemplate(organization);
        final var staff = seedStaff(organization);
        final var submitted = requestService.submitRequest(newRequestCreate(
                organization.getId(), template.getId(),
                "reject.mailfail+" + System.nanoTime() + "@example.test"));
        entityManager.flush();
        willThrow(new IllegalStateException("SMTP down"))
                .given(mailService).sendRequestRejected(any(), any());

        final var rejected = requestService.rejectRequest(
                submitted.getId(), organization.getId(), staff.getId(), "Incomplete address");
        entityManager.flush();
        entityManager.clear();

        assertThat(rejected, is(true));
        assertThat(entityManager.find(Request.class, submitted.getId()).getStatus(), is(Request.Status.REJECTED));
    }

    private Staff seedStaff(Organization organization) {
        final var staff = new Staff()
                .setOrganization(organization)
                .setFirstName("Reviewing")
                .setLastName("Staff")
                .setEmail("reviewer+" + System.nanoTime() + "@example.test")
                .setPasswordHash("$2a$10$placeholderhashvaluefortestsxxxxxxxxxxxxxxxxxxxxxxx")
                .setRole(Staff.Role.STAFF)
                .setActive(true);
        entityManager.persist(staff);
        entityManager.flush();
        return staff;
    }

    private Organization seedOrganization(String codePrefix) {
        final var organization = new Organization()
                .setType(Organization.Type.BARANGAY)
                .setName("Request Test Barangay " + codePrefix)
                .setCode(codePrefix + System.nanoTime())
                .setActive(true);
        organizationRepository.insertWithSession(organization);
        entityManager.flush();
        return organization;
    }

    private DocumentTemplate seedTemplate(Organization organization) {
        final var template = new DocumentTemplate()
                .setOrganization(organization)
                .setDocType(DocumentTemplate.DocType.BARANGAY_CLEARANCE)
                .setName("Barangay Clearance " + System.nanoTime())
                .setTemplateData("%PDF placeholder".getBytes(StandardCharsets.UTF_8))
                .setMimeType("application/pdf")
                .setActive(true);
        entityManager.persist(template);
        entityManager.flush();
        return template;
    }

    private ResidentOtp persistOtp(String email, String code, Instant expiresAt) {
        final var otp = new ResidentOtp()
                .setEmail(email)
                .setOtpCode(code)
                .setExpiresAt(expiresAt);
        entityManager.persist(otp);
        entityManager.flush();
        return otp;
    }

    private static RequestCreate newRequestCreate(UUID organizationId, UUID templateId, String email) {
        return new RequestCreate()
                .setOrganizationId(organizationId)
                .setTemplateId(templateId)
                .setEmail(email)
                .setFirstName("Test")
                .setLastName("Resident")
                .setSex("M")
                .setDateOfBirth(LocalDate.of(1990, 1, 1))
                .setStreet("Mabini St.")
                .setIdImageData(new byte[]{1, 2, 3, 4})
                .setPurpose("employment");
    }

    /**
     * Hamcrest matcher narrowed to reference-number equality. The row DTO
     * exposes more fields than these tests want to assert collectively;
     * matching on the server-generated reference is enough to identify
     * "this is the row I just submitted."
     */
    private static org.hamcrest.Matcher<com.oppshan.securedoc.dto.RequestAdminView> rowWithReference(String referenceNumber) {
        return new org.hamcrest.TypeSafeMatcher<>() {
            @Override
            protected boolean matchesSafely(com.oppshan.securedoc.dto.RequestAdminView row) {
                return referenceNumber.equals(row.getReferenceNumber());
            }

            @Override
            public void describeTo(org.hamcrest.Description description) {
                description.appendText("RequestAdminView with reference ").appendValue(referenceNumber);
            }
        };
    }
}
