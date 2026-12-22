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
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static com.oppshan.securedoc.web.AdminWebClient.buttonId;
import static com.oppshan.securedoc.web.AdminWebClient.copyViewState;
import static com.oppshan.securedoc.web.AdminWebClient.formAction;
import static com.oppshan.securedoc.web.AdminWebClient.formFields;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.not;

/**
 * End-to-end checks of the staff page's role actions over real HTTP: sign in
 * (password + OTP), pick a role in a row's dropdown the way PrimeFaces
 * posts it, confirm in the dialog, and read the stored role back; and hand
 * ownership to an admin with "Make owner".
 *
 * <p>Guards the JSF wiring that unit tests can't see -- e.g. binding the
 * dropdown to a property EL cannot write, which fails the ajax request in
 * UPDATE_MODEL_VALUES and leaves the confirm dialog empty.
 */
@QuarkusTest
class StaffRoleChangeFlowTest {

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

    @BeforeEach
    void setUp() {
        client = new AdminWebClient(base);
    }

    @Test
    void shouldConfirmAndSaveRoleChangePickedInDropdown() throws Exception {
        final var nano = System.nanoTime();
        final var slug = "role-flow-" + nano;
        final var adminEmail = "flow.admin+" + nano + "@example.test";
        final var staffEmail = "flow.staff+" + nano + "@example.test";
        final var staffId = new AtomicReference<UUID>();

        QuarkusTransaction.requiringNew().run(() -> {
            final var organization = new Organization()
                    .setType(Organization.Type.BARANGAY)
                    .setName("Role Flow Barangay " + nano)
                    .setCode(slug)
                    .setActive(true);
            organizationRepository.insertWithSession(organization);
            staffRepository.insertWithSession(new Staff()
                    .setOrganization(organization)
                    .setFirstName("Ada")
                    .setLastName("Admin")
                    .setEmail(adminEmail)
                    .setPasswordHash(passwordService.hash(PASSWORD))
                    .setRole(Staff.Role.ADMIN)
                    .setActive(true));
            final var target = new Staff()
                    .setOrganization(organization)
                    .setFirstName("Sam")
                    .setLastName("Staff")
                    .setEmail(staffEmail)
                    .setPasswordHash(passwordService.hash(PASSWORD))
                    .setRole(Staff.Role.STAFF)
                    .setActive(true);
            staffRepository.insertWithSession(target);
            staffId.set(target.getId());
        });

        client.signIn(slug, adminEmail, PASSWORD, mailService);

        final var staffPage = client.get("/admin/" + slug + "/staff/staff-management.xhtml").body();
        assertThat(staffPage, containsString(staffEmail));
        // Ada is the only active admin: her Deactivate button renders disabled.
        assertThat(staffPage, containsString("title=\"The only active admin cannot be deactivated."));
        final var selectId = roleSelectAfter(staffPage, staffEmail);
        final var staffFormAction = formAction(staffPage, "staffForm");

        // Pick ADMIN in the target row's dropdown, posted as the page's
        // onchange does it: p:ajax's default event here is "valueChange".
        final var pick = formFields(staffPage, "staffForm");
        pick.put("jakarta.faces.partial.ajax", "true");
        pick.put("jakarta.faces.source", selectId);
        pick.put("jakarta.faces.partial.execute", selectId);
        pick.put("jakarta.faces.partial.render", "roleConfirmForm");
        pick.put("jakarta.faces.behavior.event", "valueChange");
        pick.put("jakarta.faces.partial.event", "change");
        pick.put(selectId + "_input", "ADMIN");
        final var pickResponse = client.post(staffFormAction, pick, true).body();

        assertThat(pickResponse, not(containsString("<error>")));
        assertThat(pickResponse, containsString("Make Sam Staff an Admin?"));

        // Confirm in the dialog.
        final var confirmButton = buttonId(staffPage, "Change role");
        final var confirm = formFields(staffPage, "roleConfirmForm");
        copyViewState(pickResponse, confirm);
        confirm.put("jakarta.faces.partial.ajax", "true");
        confirm.put("jakarta.faces.source", confirmButton);
        confirm.put("jakarta.faces.partial.execute", confirmButton);
        confirm.put("jakarta.faces.partial.render", "staffForm");
        confirm.put(confirmButton, confirmButton);
        final var confirmResponse = client.post(formAction(staffPage, "roleConfirmForm"), confirm, true).body();

        assertThat(confirmResponse, not(containsString("<error>")));
        final var storedRole = QuarkusTransaction.requiringNew()
                .call(() -> staffRepository.findById(staffId.get()).orElseThrow().getRole());
        assertThat(storedRole, is(Staff.Role.ADMIN));
    }

    @Test
    void shouldHandOwnershipToAdminWithMakeOwner() throws Exception {
        final var nano = System.nanoTime();
        final var slug = "owner-flow-" + nano;
        final var ownerEmail = "flow.owner+" + nano + "@example.test";
        final var adminEmail = "flow.admin+" + nano + "@example.test";
        final var ownerId = new AtomicReference<UUID>();
        final var adminId = new AtomicReference<UUID>();

        QuarkusTransaction.requiringNew().run(() -> {
            final var organization = new Organization()
                    .setType(Organization.Type.BARANGAY)
                    .setName("Owner Flow Barangay " + nano)
                    .setCode(slug)
                    .setActive(true);
            organizationRepository.insertWithSession(organization);
            final var owner = new Staff()
                    .setOrganization(organization)
                    .setFirstName("Olive")
                    .setLastName("Owner")
                    .setEmail(ownerEmail)
                    .setPasswordHash(passwordService.hash(PASSWORD))
                    .setRole(Staff.Role.OWNER)
                    .setActive(true);
            staffRepository.insertWithSession(owner);
            ownerId.set(owner.getId());
            final var admin = new Staff()
                    .setOrganization(organization)
                    .setFirstName("Adam")
                    .setLastName("Admin")
                    .setEmail(adminEmail)
                    .setPasswordHash(passwordService.hash(PASSWORD))
                    .setRole(Staff.Role.ADMIN)
                    .setActive(true);
            staffRepository.insertWithSession(admin);
            adminId.set(admin.getId());
        });

        client.signIn(slug, ownerEmail, PASSWORD, mailService);

        final var staffPage = client.get("/admin/" + slug + "/staff/staff-management.xhtml").body();
        assertThat(staffPage, containsString(adminEmail));
        // The owner's row shows a label instead of a dropdown, so the only
        // dropdown on the page is the admin's.
        assertThat(staffPage.split("<select id=").length, is(2));

        // The confirm dialog is client-side; Yes submits the button itself.
        final var makeOwnerButton = buttonId(staffPage, "Make owner");
        final var transfer = formFields(staffPage, "staffForm");
        transfer.put("jakarta.faces.partial.ajax", "true");
        transfer.put("jakarta.faces.source", makeOwnerButton);
        transfer.put("jakarta.faces.partial.execute", makeOwnerButton);
        transfer.put("jakarta.faces.partial.render", "staffForm");
        transfer.put(makeOwnerButton, makeOwnerButton);
        final var transferResponse = client.post(formAction(staffPage, "staffForm"), transfer, true).body();

        assertThat(transferResponse, not(containsString("<error>")));
        assertThat(transferResponse, containsString("Adam Admin is now the owner."));
        final var storedRoles = QuarkusTransaction.requiringNew().call(() -> Map.of(
                "owner", staffRepository.findById(ownerId.get()).orElseThrow().getRole(),
                "admin", staffRepository.findById(adminId.get()).orElseThrow().getRole()));
        assertThat(storedRoles.get("owner"), is(Staff.Role.ADMIN));
        assertThat(storedRoles.get("admin"), is(Staff.Role.OWNER));
    }

    private static String roleSelectAfter(String html, String rowMarker) {
        final var rowStart = html.indexOf(rowMarker);
        final Matcher matcher = Pattern.compile("<select id=\"([^\"]+)_input\"").matcher(html);
        while (matcher.find()) {
            if (matcher.start() > rowStart) {
                return matcher.group(1);
            }
        }
        throw new IllegalStateException("no role dropdown after " + rowMarker);
    }
}
