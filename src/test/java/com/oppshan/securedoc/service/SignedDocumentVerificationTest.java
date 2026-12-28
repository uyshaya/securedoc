package com.oppshan.securedoc.service;

import com.oppshan.securedoc.dto.DocumentVerificationView.Result;
import com.oppshan.securedoc.dto.RequestCreate;
import com.oppshan.securedoc.model.Document;
import com.oppshan.securedoc.model.DocumentTemplate;
import com.oppshan.securedoc.model.Organization;
import com.oppshan.securedoc.model.Staff;
import com.oppshan.securedoc.pki.api.PkiAdministration;
import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.test.InjectMock;
import io.quarkus.test.junit.QuarkusTest;
import io.restassured.RestAssured;
import io.restassured.filter.session.SessionFilter;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.not;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;

/**
 * Verification end to end against MySQL: a request approved through the
 * real signing flow (rendering mocked, so LibreOffice isn't needed), then
 * checked the way the verifier portal checks it.
 */
@QuarkusTest
class SignedDocumentVerificationTest {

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

    // Submitting a request would otherwise try to reach the real mailer.
    @InjectMock
    MailService mailService;

    private static final String EYE_MATCH_MARKER = "verify-eye-match";

    private Issued issued;

    @BeforeEach
    void issueSignedDocument() throws IOException {
        final var renderedPdf = blankPdf();
        given(generationService.generate(any(), any(Instant.class))).willReturn(renderedPdf);
        final var seeded = QuarkusTransaction.requiringNew().call(this::seed);
        pkiAdministration.setUp(seeded.organizationId(), seeded.organizationName());
        documentService.issueForRequest(seeded.requestId(), seeded.organizationId(), seeded.staffId());
        issued = QuarkusTransaction.requiringNew().call(() -> issuedFor(seeded));
    }

    @Test
    void verifyByToken_reportsAnApprovedDocumentValidWithItsApprover() {
        final var view = verificationService.verifyByToken(issued.verificationToken()).orElseThrow();

        assertThat(view.getResult(), is(Result.VALID));
        assertThat(view.getApproverName(), is("Issuing Staff"));
        assertThat(view.getOrganizationName(), is(issued.organizationName()));
        assertThat(view.getReferenceNumber(), is(issued.referenceNumber()));
    }

    @Test
    void verifyByReference_reportsTheSameDocumentValid() {
        final var view = verificationService.verifyByReference(issued.referenceNumber()).orElseThrow();

        assertThat(view.getResult(), is(Result.VALID));
    }

    @Test
    void verifyByToken_reportsTamperedOnceAStoredByteChanges() {
        QuarkusTransaction.requiringNew().run(() -> {
            final var document = entityManager.find(Document.class, issued.documentId());
            final var altered = document.getDocumentData().clone();
            altered[100] ^= 0x01;
            document.setDocumentData(altered);
        });

        assertThat(verificationService.verifyByToken(issued.verificationToken()).orElseThrow().getResult(),
                is(Result.TAMPERED));
    }

    @Test
    void verifyByToken_reportsRevokedOnceTheLeafIsRevoked() {
        QuarkusTransaction.requiringNew().run(() -> entityManager
                .createNativeQuery("UPDATE certificate SET revoked_at = :revokedAt WHERE id = :id")
                .setParameter("revokedAt", Instant.now())
                .setParameter("id", issued.leafId().toString())
                .executeUpdate());

        assertThat(verificationService.verifyByToken(issued.verificationToken()).orElseThrow().getResult(),
                is(Result.REVOKED));
    }

    @Test
    void verifyPage_openedFromTheQrCode_showsTheResultStraightAway() {
        final var page = RestAssured.given()
                .queryParam("token", issued.verificationToken())
                .get("/verify.xhtml")
                .then().statusCode(200)
                .extract().asString();

        assertThat(page, containsString("verify-result-VALID"));
        assertThat(page, containsString("Issuing Staff"));
        assertThat(page, containsString(issued.referenceNumber()));
        assertThat(page, containsString(EYE_MATCH_MARKER));
    }

    @Test
    void verifyPage_withUnknownToken_showsNotFound() {
        final var page = RestAssured.given()
                .queryParam("token", UUID.randomUUID().toString())
                .get("/verify.xhtml")
                .then().statusCode(200)
                .extract().asString();

        assertThat(page, containsString("No issued document matches"));
    }

    @Test
    void verifyUpload_ofTheIssuedPdf_reportsValidForTheFileItself() {
        final var view = verificationService.verifyUpload(issued.pdfBytes()).orElseThrow();

        assertThat(view.getResult(), is(Result.VALID));
        assertThat(view.isFileChecked(), is(true));
        assertThat(view.getReferenceNumber(), is(issued.referenceNumber()));
    }

    @Test
    void verifyUpload_withOneByteChanged_findsNoMatch() {
        final var altered = issued.pdfBytes().clone();
        altered[100] ^= 0x01;

        assertThat(verificationService.verifyUpload(altered).isEmpty(), is(true));
    }

    @Test
    void verifyUpload_withBytesAppended_findsNoMatch() {
        final var appended = Arrays.copyOf(issued.pdfBytes(), issued.pdfBytes().length + 1);
        appended[appended.length - 1] = '\n';

        assertThat(verificationService.verifyUpload(appended).isEmpty(), is(true));
    }

    @Test
    void verifyByQrImage_ofTheStampedPage_reportsTheDocumentValid() throws IOException {
        final var view = verificationService.verifyByQrImage(firstPageAsPng(issued.pdfBytes())).orElseThrow();

        assertThat(view.getResult(), is(Result.VALID));
        assertThat(view.isFileChecked(), is(false));
        assertThat(view.getReferenceNumber(), is(issued.referenceNumber()));
    }

    @Test
    void verifyPage_quickCheckCard_opensTheStepsReferenceFormAndImageUpload() {
        final var browser = new VerifyPageBrowser();

        final var panel = browser.openCard("verifyOptionsForm:optionQuickCheck");

        assertThat(panel, containsString("verifyReferenceForm"));
        assertThat(panel, containsString("verifyQrImageForm"));
        assertThat(panel, containsString("Scan the QR code"));
    }

    @Test
    void verifyPage_referenceCheck_showsTheResultWithTheEyeMatchWarning() {
        final var browser = new VerifyPageBrowser();
        browser.openCard("verifyOptionsForm:optionQuickCheck");

        final var result = browser.checkReference(issued.referenceNumber());

        assertThat(result, containsString("verify-result-VALID"));
        assertThat(result, containsString(EYE_MATCH_MARKER));
    }

    @Test
    void verifyPage_qrImageUpload_showsTheResultWithTheEyeMatchWarning() throws IOException {
        final var browser = new VerifyPageBrowser();
        browser.openCard("verifyOptionsForm:optionQuickCheck");

        final var page = browser.upload("verifyQrImageForm", "verifyQrImageForm:btnVerifyQrImage",
                "page.png", "image/png", firstPageAsPng(issued.pdfBytes()));

        assertThat(page, containsString("verify-result-VALID"));
        assertThat(page, containsString(EYE_MATCH_MARKER));
    }

    @Test
    void verifyPage_fullProofUpload_ofTheIssuedPdf_showsValidWithoutTheWarning() {
        final var browser = new VerifyPageBrowser();
        browser.openCard("verifyOptionsForm:optionFullProof");

        final var page = browser.upload("verifyUploadForm", "verifyUploadForm:btnVerifyUpload",
                "document.pdf", "application/pdf", issued.pdfBytes());

        assertThat(page, containsString("verify-result-VALID"));
        assertThat(page, not(containsString(EYE_MATCH_MARKER)));
        assertThat(page, containsString("unchanged byte for byte"));
    }

    @Test
    void verifyPage_fullProofUpload_ofAnAlteredPdf_showsNoMatch() {
        final var altered = issued.pdfBytes().clone();
        altered[100] ^= 0x01;
        final var browser = new VerifyPageBrowser();
        browser.openCard("verifyOptionsForm:optionFullProof");

        final var page = browser.upload("verifyUploadForm", "verifyUploadForm:btnVerifyUpload",
                "document.pdf", "application/pdf", altered);

        assertThat(page, containsString("No issued document matches this file"));
        assertThat(page, not(containsString("verify-result-")));
    }

    @Test
    void verifyByToken_withUnknownToken_findsNothing() {
        assertThat(verificationService.verifyByToken(UUID.randomUUID().toString()).isEmpty(), is(true));
    }

    private Issued issuedFor(Seeded seeded) {
        final var document = entityManager
                .createQuery("FROM Document WHERE request.id = :requestId", Document.class)
                .setParameter("requestId", seeded.requestId())
                .getSingleResult();
        return new Issued(document.getId(), document.getVerificationToken(), document.getCertificateId(),
                seeded.referenceNumber(), seeded.organizationName(), document.getDocumentData());
    }

    private Seeded seed() {
        final var organization = new Organization()
                .setType(Organization.Type.BARANGAY)
                .setName("Verification Signed Barangay " + System.nanoTime())
                .setCode("VSB-" + System.nanoTime())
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

        final var staff = new Staff()
                .setOrganization(organization)
                .setFirstName("Issuing")
                .setLastName("Staff")
                .setEmail("verifier-issuer+" + System.nanoTime() + "@example.test")
                .setPasswordHash("$2a$10$placeholderhashvaluefortestsxxxxxxxxxxxxxxxxxxxxxxx")
                .setRole(Staff.Role.ADMIN)
                .setActive(true);
        entityManager.persist(staff);
        entityManager.flush();

        final var submitted = requestService.submitRequest(new RequestCreate()
                .setOrganizationId(organization.getId())
                .setTemplateId(template.getId())
                .setEmail("verifier-resident+" + System.nanoTime() + "@example.test")
                .setFirstName("Test")
                .setLastName("Resident")
                .setSex("F")
                .setDateOfBirth(LocalDate.of(1990, 1, 1))
                .setStreet("Mabini St.")
                .setIdImageData(new byte[]{1, 2, 3, 4})
                .setPurpose("employment"));
        return new Seeded(organization.getId(), organization.getName(), staff.getId(), submitted.getId(),
                submitted.getReferenceNumber());
    }

    private static byte[] blankPdf() throws IOException {
        try (final var document = new PDDocument()) {
            document.addPage(new PDPage(PDRectangle.A4));
            final var output = new ByteArrayOutputStream();
            document.save(output);
            return output.toByteArray();
        }
    }

    private record Seeded(UUID organizationId, String organizationName, UUID staffId, UUID requestId,
                          String referenceNumber) {
    }

    private record Issued(UUID documentId, String verificationToken, UUID leafId, String referenceNumber,
                          String organizationName, byte[] pdfBytes) {
    }

    /**
     * Page 1 rendered at 200 dpi, as a phone photo of the printout would
     * show it.
     */
    private static byte[] firstPageAsPng(byte[] pdfBytes) throws IOException {
        try (final var document = Loader.loadPDF(pdfBytes)) {
            final var image = new PDFRenderer(document).renderImageWithDPI(0, 200);
            final var output = new ByteArrayOutputStream();
            ImageIO.write(image, "png", output);
            return output.toByteArray();
        }
    }

    /**
     * Drives {@code /verify.xhtml} the way PrimeFaces does: one session,
     * the view state carried from response to request, card clicks and the
     * reference check as ajax posts, uploads as multipart form posts.
     */
    private static final class VerifyPageBrowser {

        private static final Pattern VIEW_STATE_INPUT =
                Pattern.compile("name=\"jakarta\\.faces\\.ViewState\"[^>]*value=\"([^\"]+)\"");
        private static final Pattern VIEW_STATE_UPDATE =
                Pattern.compile("jakarta\\.faces\\.ViewState[^\"]*\"><!\\[CDATA\\[([^\\]]+)]]>");

        // MyFaces decodes a form only when its hidden <form id>_SUBMIT field comes back.
        private static final String FORM_SUBMITTED_SUFFIX = "_SUBMIT";

        private final SessionFilter session = new SessionFilter();
        private final String action;
        private String viewState;
        private String lastPartialResponse = "";

        VerifyPageBrowser() {
            final var page = RestAssured.given().filter(session).get("/verify.xhtml")
                    .then().statusCode(200).extract().asString();
            // RestAssured would encode the ;jsessionid path parameter; the session cookie carries it anyway.
            action = formAction(page, "verifyOptionsForm").replaceFirst(";jsessionid=[^?]*", "");
            viewState = firstMatch(VIEW_STATE_INPUT, page);
        }

        String openCard(String linkId) {
            return ajax("verifyOptionsForm", linkId, linkId, Map.of());
        }

        String checkReference(String referenceNumber) {
            return ajax("verifyReferenceForm", "verifyReferenceForm:btnVerifyReference", "verifyReferenceForm",
                    Map.of("verifyReferenceForm:referenceInput", referenceNumber));
        }

        String upload(String formId, String buttonId, String fileName, String contentType, byte[] content) {
            final var page = RestAssured.given().filter(session)
                    .multiPart(formId + FORM_SUBMITTED_SUFFIX, "1")
                    .multiPart("jakarta.faces.ViewState", viewState)
                    .multiPart(buttonId, "")
                    .multiPart(fileInputName(formId), fileName, content, contentType)
                    .post(action)
                    .then().statusCode(200).extract().asString();
            viewState = firstMatch(VIEW_STATE_INPUT, page);
            return page;
        }

        private String ajax(String formId, String sourceId, String execute, Map<String, String> fields) {
            final var response = RestAssured.given().filter(session)
                    .header("Faces-Request", "partial/ajax")
                    .contentType("application/x-www-form-urlencoded; charset=UTF-8")
                    .formParam(formId + FORM_SUBMITTED_SUFFIX, "1")
                    .formParam("jakarta.faces.ViewState", viewState)
                    .formParam("jakarta.faces.partial.ajax", "true")
                    .formParam("jakarta.faces.source", sourceId)
                    .formParam("jakarta.faces.partial.execute", execute)
                    .formParam("jakarta.faces.partial.render", "verifyBody")
                    .formParam(sourceId, sourceId)
                    .formParams(fields)
                    .post(action)
                    .then().statusCode(200).extract().asString();
            final Matcher update = VIEW_STATE_UPDATE.matcher(response);
            if (update.find()) {
                viewState = update.group(1);
            }
            lastPartialResponse = response;
            return response;
        }

        private String fileInputName(String formId) {
            final Matcher matcher = Pattern.compile("<input[^>]*type=\"file\"[^>]*name=\"(" + Pattern.quote(formId)
                    + ":[^\"]+)\"").matcher(lastPartialResponse);
            assertThat("file input in " + formId, matcher.find(), is(true));
            return matcher.group(1);
        }

        private static String formAction(String html, String formId) {
            final Matcher matcher = Pattern.compile("<form id=\"" + Pattern.quote(formId)
                    + "\"[^>]*action=\"([^\"]+)\"").matcher(html);
            assertThat("form " + formId, matcher.find(), is(true));
            return matcher.group(1).replace("&amp;", "&");
        }

        private static String firstMatch(Pattern pattern, String text) {
            final Matcher matcher = pattern.matcher(text);
            assertThat(pattern.pattern(), matcher.find(), is(true));
            return matcher.group(1);
        }
    }
}
