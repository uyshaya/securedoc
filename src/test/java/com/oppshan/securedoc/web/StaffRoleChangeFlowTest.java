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
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.net.URI;
import java.net.URL;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.notNullValue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.verify;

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
    private static final Pattern VIEW_STATE_UPDATE =
            Pattern.compile("jakarta\\.faces\\.ViewState[^\"]*\"><!\\[CDATA\\[([^\\]]+)]]>");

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

    private final Map<String, String> cookies = new LinkedHashMap<>();
    private final HttpClient http = HttpClient.newBuilder()
            .followRedirects(HttpClient.Redirect.NEVER)
            .build();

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

        signIn(slug, adminEmail);

        final var staffPage = get("/admin/" + slug + "/staff/staff-management.xhtml").body();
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
        final var pickResponse = post(staffFormAction, pick, true).body();

        assertThat(pickResponse, not(containsString("<error>")));
        assertThat(pickResponse, containsString("Make Sam Staff an Admin?"));

        // Confirm in the dialog.
        final var confirmButton = buttonId(staffPage, "Change role");
        final var confirm = formFields(staffPage, "roleConfirmForm");
        final Matcher viewState = VIEW_STATE_UPDATE.matcher(pickResponse);
        if (viewState.find()) {
            confirm.put("jakarta.faces.ViewState", viewState.group(1));
        }
        confirm.put("jakarta.faces.partial.ajax", "true");
        confirm.put("jakarta.faces.source", confirmButton);
        confirm.put("jakarta.faces.partial.execute", confirmButton);
        confirm.put("jakarta.faces.partial.render", "staffForm");
        confirm.put(confirmButton, confirmButton);
        final var confirmResponse = post(formAction(staffPage, "roleConfirmForm"), confirm, true).body();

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

        signIn(slug, ownerEmail);

        final var staffPage = get("/admin/" + slug + "/staff/staff-management.xhtml").body();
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
        final var transferResponse = post(formAction(staffPage, "staffForm"), transfer, true).body();

        assertThat(transferResponse, not(containsString("<error>")));
        assertThat(transferResponse, containsString("Adam Admin is now the owner."));
        final var storedRoles = QuarkusTransaction.requiringNew().call(() -> Map.of(
                "owner", staffRepository.findById(ownerId.get()).orElseThrow().getRole(),
                "admin", staffRepository.findById(adminId.get()).orElseThrow().getRole()));
        assertThat(storedRoles.get("owner"), is(Staff.Role.ADMIN));
        assertThat(storedRoles.get("admin"), is(Staff.Role.OWNER));
    }

    private void signIn(String slug, String email) throws Exception {
        var page = get("/admin/" + slug + "/login.xhtml").body();
        var form = formFields(page, "loginForm");
        form.put("loginForm:email", email);
        form.put("loginForm:password", PASSWORD);
        form.put(buttonId(page, "Continue"), "");
        page = post(formAction(page, "loginForm"), form, false).body();

        final var otp = ArgumentCaptor.forClass(String.class);
        verify(mailService).sendStaffOtp(anyString(), otp.capture());
        form = formFields(page, "loginForm");
        form.put("loginForm:otpInput", otp.getValue());
        form.put(buttonId(page, "Verify and Sign In"), "");
        post(formAction(page, "loginForm"), form, false);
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

    private HttpResponse<String> get(String path) throws Exception {
        return followRedirects(send(HttpRequest.newBuilder(resolve(path)).GET()));
    }

    private HttpResponse<String> post(String action, Map<String, String> fields, boolean ajax) throws Exception {
        final var body = fields.entrySet().stream()
                .map(entry -> encode(entry.getKey()) + "=" + encode(entry.getValue()))
                .collect(Collectors.joining("&"));
        final var builder = HttpRequest.newBuilder(resolve(action))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(body));
        if (ajax) {
            builder.header("Faces-Request", "partial/ajax");
        }
        return followRedirects(send(builder));
    }

    private HttpResponse<String> followRedirects(HttpResponse<String> response) throws Exception {
        var current = response;
        while (current.statusCode() / 100 == 3) {
            final var location = current.headers().firstValue("Location").orElseThrow();
            current = send(HttpRequest.newBuilder(resolve(location)).GET());
        }
        return current;
    }

    private HttpResponse<String> send(HttpRequest.Builder builder) throws Exception {
        if (!cookies.isEmpty()) {
            builder.header("Cookie", cookies.entrySet().stream()
                    .map(entry -> entry.getKey() + "=" + entry.getValue())
                    .collect(Collectors.joining("; ")));
        }
        final var response = http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
        for (final var setCookie : response.headers().allValues("Set-Cookie")) {
            final var pair = setCookie.split(";", 2)[0].split("=", 2);
            cookies.put(pair[0], pair[1]);
        }
        return response;
    }

    private URI resolve(String pathOrUrl) {
        return URI.create(base.toString()).resolve(pathOrUrl);
    }

    private static String formAction(String html, String formId) {
        final Matcher matcher = Pattern.compile(
                "<form id=\"" + Pattern.quote(formId) + "\"[^>]*action=\"([^\"]+)\"").matcher(html);
        assertThat("form " + formId, matcher.find(), is(true));
        return matcher.group(1).replace("&amp;", "&");
    }

    private static Map<String, String> formFields(String html, String formId) {
        final var start = html.indexOf("<form id=\"" + formId + "\"");
        assertThat("form " + formId, start >= 0, is(true));
        final var formHtml = html.substring(start, html.indexOf("</form>", start));
        final var fields = new LinkedHashMap<String, String>();
        final Matcher matcher = Pattern.compile("<input[^>]*type=\"hidden\"[^>]*>").matcher(formHtml);
        while (matcher.find()) {
            final var name = attribute(matcher.group(), "name");
            if (name != null) {
                final var value = attribute(matcher.group(), "value");
                fields.put(name, value == null ? "" : value.replace("&amp;", "&"));
            }
        }
        return fields;
    }

    private static String buttonId(String html, String label) {
        final Matcher matcher = Pattern.compile(
                "<button id=\"([^\"]+)\"[^>]*>(?:(?!</button>).)*" + Pattern.quote(label),
                Pattern.DOTALL).matcher(html);
        assertThat("button '" + label + "'", matcher.find(), is(true));
        final var id = matcher.group(1);
        assertThat(id, is(notNullValue()));
        return id;
    }

    private static String attribute(String tag, String name) {
        final Matcher matcher = Pattern.compile("\\b" + name + "=\"([^\"]*)\"").matcher(tag);
        if (matcher.find()) {
            return matcher.group(1);
        }
        return null;
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }
}
