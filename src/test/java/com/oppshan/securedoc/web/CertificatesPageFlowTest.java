package com.oppshan.securedoc.web;

import com.oppshan.securedoc.dto.DocumentVerificationView.Result;
import com.oppshan.securedoc.dto.RequestCreate;
import com.oppshan.securedoc.model.DocumentTemplate;
import com.oppshan.securedoc.model.Organization;
import com.oppshan.securedoc.model.Staff;
import com.oppshan.securedoc.pki.api.PkiAdministration;
import com.oppshan.securedoc.repository.DocumentTemplateRepository;
import com.oppshan.securedoc.repository.OrganizationRepository;
import com.oppshan.securedoc.repository.StaffRepository;
import com.oppshan.securedoc.service.DocumentGenerationService;
import com.oppshan.securedoc.service.DocumentService;
import com.oppshan.securedoc.service.MailService;
import com.oppshan.securedoc.service.PasswordService;
import com.oppshan.securedoc.service.RequestService;
import com.oppshan.securedoc.service.VerificationService;
import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.test.InjectMock;
import io.quarkus.test.common.http.TestHTTPResource;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.BeforeEach;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.UUID;

import static com.oppshan.securedoc.web.AdminWebClient.buttonId;
import static com.oppshan.securedoc.web.AdminWebClient.copyViewState;
import static com.oppshan.securedoc.web.AdminWebClient.formAction;
import static com.oppshan.securedoc.web.AdminWebClient.formFields;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.not;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;

/**
 * The owner's Certificates page over real HTTP: one click sets signing up
 * under the SecureDoc root; a second click from a stale page is refused; the
 * owner revokes a document by reference and reports the signing key
 * compromised; an admin is turned away.
 */
@QuarkusTest
class CertificatesPageFlowTest {

    private static final String PASSWORD = "FlowTest!Pass123";

    @TestHTTPResource("/")
    URL base;

    @Inject
    OrganizationRepository organizationRepository;

    @Inject
    StaffRepository staffRepository;

    @Inject
    PasswordService passwordService;

    @Inject
    DocumentTemplateRepository documentTemplateRepository;

    @Inject
    PkiAdministration pkiAdministration;

    @Inject
    RequestService requestService;

    @Inject
    DocumentService documentService;

    @Inject
    VerificationService verificationService;

    @InjectMock
    MailService mailService;

    // Rendering is mocked, so approving needs no LibreOffice.
    @InjectMock
    DocumentGenerationService generationService;

    private AdminWebClient client;
    private String slug;
    private String ownerEmail;
    private String adminEmail;
    private long uniqueSuffix;
    private UUID organizationId;

    @BeforeEach
    void seedOrganization() {
        client = new AdminWebClient(base);
        uniqueSuffix = System.nanoTime();
        slug = "certificates-flow-" + uniqueSuffix;
        ownerEmail = "flow.owner+" + uniqueSuffix + "@example.test";
        adminEmail = "flow.admin+" + uniqueSuffix + "@example.test";

        QuarkusTransaction.requiringNew().run(() -> {
            final var organization = new Organization()
                    .setType(Organization.Type.BARANGAY)
                    .setName("Certificates Flow Barangay " + uniqueSuffix)
                    .setCode(slug)
                    .setActive(true);
            organizationRepository.insertWithSession(organization);
            organizationId = organization.getId();
            staffRepository.insertWithSession(staff(organization, ownerEmail, Staff.Role.OWNER));
            staffRepository.insertWithSession(staff(organization, adminEmail, Staff.Role.ADMIN));
        });
    }

    @Test
    void ownerSetsUpSigningWithOneClick() throws Exception {
        client.signIn(slug, ownerEmail, PASSWORD, mailService);
        var page = client.get(certificatesPath()).body();
        assertThat(page, containsString("Signing isn't set up yet."));

        page = clickButton(page, "setUpForm", "Set up signing");

        assertThat(page, containsString("Signing is set up."));
        assertThat(page, containsString("SecureDoc root"));
        assertThat(page, containsString("CN=SecureDoc Root CA"));
        assertThat(page, containsString("Certificates Flow Barangay " + uniqueSuffix + " Issuing CA"));
        assertThat(page, not(containsString("Set up signing")));
    }

    @Test
    void ownerWhoseSetUpPageIsStaleSeesAlreadySetUp() throws Exception {
        client.signIn(slug, ownerEmail, PASSWORD, mailService);
        final var firstPage = client.get(certificatesPath()).body();
        final var secondPage = client.get(certificatesPath()).body();
        clickButton(firstPage, "setUpForm", "Set up signing");

        final var page = clickButton(secondPage, "setUpForm", "Set up signing");

        assertThat(page, containsString("Signing is already set up."));
    }

    @Test
    void adminIsSentToDashboardWithoutCertificatesLink() throws Exception {
        client.signIn(slug, adminEmail, PASSWORD, mailService);

        final var response = client.get(certificatesPath());

        assertThat(response.uri().getPath(), containsString("/dashboard.xhtml"));
        assertThat(response.body(), containsString("You don't have access to that section."));
        assertThat(response.body(), not(containsString("/certificates/certificates.xhtml")));
    }

    @Test
    void ownerRevokesADocumentByItsReference() throws Exception {
        final var referenceNumber = issueSignedDocument();
        client.signIn(slug, ownerEmail, PASSWORD, mailService);
        final var page = client.get(certificatesPath()).body();
        assertThat(page, containsString("Revoking a document revokes that certificate"));
        assertThat(page, containsString("No document has been revoked."));

        final var fields = formFields(page, "findDocumentForm");
        fields.put("findDocumentForm:referenceInput", referenceNumber.toUpperCase());
        final var found = ajaxClick(page, fields, "findDocumentForm", "findDocumentForm:btnFindDocument");

        assertThat(found, containsString("Revoke this document"));
        assertThat(found, containsString("Flow OWNER"));

        final var confirm = formFields(page, "revokeDialogForm");
        copyViewState(found, confirm);
        confirm.put("revokeDialogForm:revokeNote", "Issued to the wrong resident");
        final var revoked = ajaxClick(page, confirm, "revokeDialogForm", "revokeDialogForm:btnConfirmRevoke");

        assertThat(revoked, containsString("The document is revoked."));
        assertThat(revoked, containsString("Revoked documents"));
        assertThat(revoked, containsString("Issued in error or forged"));
        assertThat(revoked, not(containsString("No document has been revoked.")));
        assertThat(revoked, not(containsString("btnOpenRevoke")));
        assertThat(verificationService.verifyByReference(referenceNumber).orElseThrow().getResult(),
                is(Result.REVOKED));
    }

    @Test
    void ownerReportsTheSigningKeyCompromised() throws Exception {
        issueSignedDocument();
        client.signIn(slug, ownerEmail, PASSWORD, mailService);
        final var page = client.get(certificatesPath()).body();
        assertThat(page, containsString("Report key compromise"));

        final var fields = formFields(page, "compromiseDialogForm");
        // Now, in Philippine time: after the signing certificate began, not in the future.
        final var now = LocalDateTime.now(ZoneId.of("Asia/Manila")).truncatedTo(ChronoUnit.SECONDS);
        fields.put("compromiseDialogForm:compromisedSince_input",
                now.format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")));
        final var reported = ajaxClick(page, fields, "compromiseDialogForm",
                "compromiseDialogForm:btnConfirmCompromise");

        assertThat(reported, containsString("The signing certificate is revoked."));
        assertThat(reported, containsString("Revoked issuing certificates"));
        assertThat(reported, containsString("Revoked for key compromise"));
        assertThat(reported, containsString("No document has been revoked."));
        assertThat(reported, containsString("Set up signing"));
    }

    @Test
    void ownerCantReportACompromiseInTheFuture() throws Exception {
        issueSignedDocument();
        client.signIn(slug, ownerEmail, PASSWORD, mailService);
        final var page = client.get(certificatesPath()).body();

        final var fields = formFields(page, "compromiseDialogForm");
        fields.put("compromiseDialogForm:compromisedSince_input", LocalDateTime.now(ZoneId.of("Asia/Manila"))
                .plusHours(1).format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")));
        final var refused = ajaxClick(page, fields, "compromiseDialogForm",
                "compromiseDialogForm:btnConfirmCompromise");

        assertThat(refused, containsString("Choose a time that isn't in the future"));
        assertThat(refused, containsString("Report key compromise"));
    }

    @Test
    void ownerSeesWhyAnUnknownReferenceCantBeRevoked() throws Exception {
        client.signIn(slug, ownerEmail, PASSWORD, mailService);
        final var page = client.get(certificatesPath()).body();

        final var fields = formFields(page, "findDocumentForm");
        fields.put("findDocumentForm:referenceInput", "no-such-reference");
        final var response = ajaxClick(page, fields, "findDocumentForm", "findDocumentForm:btnFindDocument");

        assertThat(response, containsString("No document with reference no-such-reference was issued here."));
    }

    /**
     * Posts {@code formId} the way a PrimeFaces ajax button does, rendering
     * the parts the page's buttons update, and returns the partial
     * response.
     */
    private String ajaxClick(String page, Map<String, String> fields, String formId, String buttonClientId)
            throws Exception {
        fields.put(buttonClientId, buttonClientId);
        fields.put("jakarta.faces.partial.ajax", "true");
        fields.put("jakarta.faces.source", buttonClientId);
        fields.put("jakarta.faces.partial.execute", formId);
        fields.put("jakarta.faces.partial.render", "certificatesBody revokeDialogForm compromiseDialogForm");
        return client.post(formAction(page, formId), fields, true).body();
    }

    /**
     * Sets signing up and approves one request through the real signing
     * flow; returns its reference number.
     */
    private String issueSignedDocument() throws IOException {
        given(generationService.generate(any(), any(Instant.class))).willReturn(blankPdf());
        final var seeded = QuarkusTransaction.requiringNew().call(() -> {
            final var organization = organizationRepository.findById(organizationId).orElseThrow();
            final var template = documentTemplateRepository.insertWithSession(new DocumentTemplate()
                    .setOrganization(organization)
                    .setDocType(DocumentTemplate.DocType.BARANGAY_CLEARANCE)
                    .setName("Barangay Clearance " + uniqueSuffix)
                    .setTemplateData("template placeholder".getBytes(StandardCharsets.UTF_8))
                    .setMimeType("application/vnd.openxmlformats-officedocument.wordprocessingml.document")
                    .setActive(true));
            final var owner = staffRepository.findByEmailAndOrganizationId(ownerEmail, organization.getId())
                    .orElseThrow();
            return new SeededTemplate(organization.getId(), organization.getName(), template.getId(),
                    owner.getId());
        });
        pkiAdministration.setUp(seeded.organizationId(), seeded.organizationName());
        final var submitted = QuarkusTransaction.requiringNew().call(() -> requestService.submitRequest(
                new RequestCreate()
                        .setOrganizationId(seeded.organizationId())
                        .setTemplateId(seeded.templateId())
                        .setEmail("flow.resident+" + uniqueSuffix + "@example.test")
                        .setFirstName("Flow")
                        .setLastName("Resident")
                        .setSex("F")
                        .setDateOfBirth(LocalDate.of(1990, 1, 1))
                        .setStreet("Mabini St.")
                        .setIdImageData(new byte[]{1, 2, 3, 4})
                        .setPurpose("employment")));
        documentService.issueForRequest(submitted.getId(), seeded.organizationId(), seeded.ownerId());
        return submitted.getReferenceNumber();
    }

    private static byte[] blankPdf() throws IOException {
        try (final var document = new PDDocument()) {
            document.addPage(new PDPage(PDRectangle.A4));
            final var output = new ByteArrayOutputStream();
            document.save(output);
            return output.toByteArray();
        }
    }

    private record SeededTemplate(UUID organizationId, String organizationName, UUID templateId, UUID ownerId) {
    }

    private String certificatesPath() {
        return "/admin/" + slug + "/certificates/certificates.xhtml";
    }

    /**
     * Submits {@code formId} with the labelled button, without ajax, and
     * returns the page that comes back.
     */
    private String clickButton(String page, String formId, String buttonLabel) throws Exception {
        final var fields = formFields(page, formId);
        fields.put(buttonId(page, buttonLabel), "");
        return client.post(formAction(page, formId), fields, false).body();
    }

    private Staff staff(Organization organization, String email, Staff.Role role) {
        return new Staff()
                .setOrganization(organization)
                .setFirstName("Flow")
                .setLastName(role.name())
                .setEmail(email)
                .setPasswordHash(passwordService.hash(PASSWORD))
                .setRole(role)
                .setActive(true);
    }
}
