package com.oppshan.securedoc.web;

import com.oppshan.securedoc.service.MailService;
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
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.notNullValue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.verify;

/**
 * A browser stand-in for HTTP-level admin tests: keeps cookies, follows
 * redirects, signs in with password + OTP, and reads JSF forms out of the
 * rendered HTML so tests can post them the way PrimeFaces does.
 */
final class AdminWebClient {

    static final Pattern VIEW_STATE_UPDATE =
            Pattern.compile("jakarta\\.faces\\.ViewState[^\"]*\"><!\\[CDATA\\[([^\\]]+)]]>");

    private final URL base;
    private final Map<String, String> cookies = new LinkedHashMap<>();
    private final HttpClient http = HttpClient.newBuilder()
            .followRedirects(HttpClient.Redirect.NEVER)
            .build();

    AdminWebClient(URL base) {
        this.base = base;
    }

    /**
     * Signs in on the organization's login page. {@code mailService} must be
     * the test's {@code @InjectMock}, so the OTP can be read from the call.
     */
    void signIn(String slug, String email, String password, MailService mailService) throws Exception {
        var page = get("/admin/" + slug + "/login.xhtml").body();
        var form = formFields(page, "loginForm");
        form.put("loginForm:email", email);
        form.put("loginForm:password", password);
        form.put(buttonId(page, "Continue"), "");
        page = post(formAction(page, "loginForm"), form, false).body();

        final var otp = ArgumentCaptor.forClass(String.class);
        verify(mailService).sendStaffOtp(anyString(), otp.capture());
        form = formFields(page, "loginForm");
        form.put("loginForm:otpInput", otp.getValue());
        form.put(buttonId(page, "Verify and Sign In"), "");
        post(formAction(page, "loginForm"), form, false);
    }

    HttpResponse<String> get(String path) throws Exception {
        return followRedirects(send(HttpRequest.newBuilder(resolve(path)).GET(),
                HttpResponse.BodyHandlers.ofString()));
    }

    HttpResponse<String> post(String action, Map<String, String> fields, boolean ajax) throws Exception {
        return followRedirects(send(postRequest(action, fields, ajax), HttpResponse.BodyHandlers.ofString()));
    }

    /**
     * A non-ajax form post whose response is a file download.
     */
    HttpResponse<byte[]> postForBytes(String action, Map<String, String> fields) throws Exception {
        return send(postRequest(action, fields, false), HttpResponse.BodyHandlers.ofByteArray());
    }

    static String formAction(String html, String formId) {
        final Matcher matcher = Pattern.compile(
                "<form id=\"" + Pattern.quote(formId) + "\"[^>]*action=\"([^\"]+)\"").matcher(html);
        assertThat("form " + formId, matcher.find(), is(true));
        return matcher.group(1).replace("&amp;", "&");
    }

    static Map<String, String> formFields(String html, String formId) {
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

    static String buttonId(String html, String label) {
        final Matcher matcher = Pattern.compile(
                "<button id=\"([^\"]+)\"[^>]*>(?:(?!</button>).)*" + Pattern.quote(label),
                Pattern.DOTALL).matcher(html);
        assertThat("button '" + label + "'", matcher.find(), is(true));
        final var id = matcher.group(1);
        assertThat(id, is(notNullValue()));
        return id;
    }

    /**
     * The view state from a partial response, for the next post from the
     * same view.
     */
    static void copyViewState(String partialResponse, Map<String, String> fields) {
        final Matcher viewState = VIEW_STATE_UPDATE.matcher(partialResponse);
        if (viewState.find()) {
            fields.put("jakarta.faces.ViewState", viewState.group(1));
        }
    }

    private HttpRequest.Builder postRequest(String action, Map<String, String> fields, boolean ajax) {
        final var body = fields.entrySet().stream()
                .map(entry -> encode(entry.getKey()) + "=" + encode(entry.getValue()))
                .collect(Collectors.joining("&"));
        final var builder = HttpRequest.newBuilder(resolve(action))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(body));
        if (ajax) {
            builder.header("Faces-Request", "partial/ajax");
        }
        return builder;
    }

    private HttpResponse<String> followRedirects(HttpResponse<String> response) throws Exception {
        var current = response;
        while (current.statusCode() / 100 == 3) {
            final var location = current.headers().firstValue("Location").orElseThrow();
            current = send(HttpRequest.newBuilder(resolve(location)).GET(), HttpResponse.BodyHandlers.ofString());
        }
        return current;
    }

    private <T> HttpResponse<T> send(HttpRequest.Builder builder, HttpResponse.BodyHandler<T> bodyHandler)
            throws Exception {
        if (!cookies.isEmpty()) {
            builder.header("Cookie", cookies.entrySet().stream()
                    .map(entry -> entry.getKey() + "=" + entry.getValue())
                    .collect(Collectors.joining("; ")));
        }
        final var response = http.send(builder.build(), bodyHandler);
        for (final var setCookie : response.headers().allValues("Set-Cookie")) {
            final var pair = setCookie.split(";", 2)[0].split("=", 2);
            cookies.put(pair[0], pair[1]);
        }
        return response;
    }

    private URI resolve(String pathOrUrl) {
        return URI.create(base.toString()).resolve(pathOrUrl);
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
