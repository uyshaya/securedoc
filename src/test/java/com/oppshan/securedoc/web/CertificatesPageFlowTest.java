package com.oppshan.securedoc.web;

import com.oppshan.securedoc.model.Organization;
import com.oppshan.securedoc.model.Staff;
import com.oppshan.securedoc.repository.OrganizationRepository;
import com.oppshan.securedoc.repository.StaffRepository;
import com.oppshan.securedoc.service.MailService;
import com.oppshan.securedoc.service.PasswordService;
import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.test.InjectMock;
import io.quarkus.test.common.http.TestHTTPResource;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.URL;

import static com.oppshan.securedoc.web.AdminWebClient.buttonId;
import static com.oppshan.securedoc.web.AdminWebClient.formAction;
import static com.oppshan.securedoc.web.AdminWebClient.formFields;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;

/**
 * The owner's Certificates page over real HTTP: one click sets signing up
 * under the SecureDoc root; a second click from a stale page is refused; an
 * admin is turned away.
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

    @InjectMock
    MailService mailService;

    private AdminWebClient client;
    private String slug;
    private String ownerEmail;
    private String adminEmail;
    private long uniqueSuffix;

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
