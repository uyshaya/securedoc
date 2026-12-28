package com.oppshan.securedoc.web;

import io.quarkus.test.junit.QuarkusTest;
import io.restassured.RestAssured;
import org.junit.jupiter.api.Test;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.endsWith;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.not;

/**
 * A post from a {@code /verify.xhtml} view the server no longer has (the
 * session timed out, or the server restarted) lands on a fresh page that
 * explains it, never on the error page.
 */
@QuarkusTest
class VerifyPageExpiryFlowTest {

    private static final Pattern VIEW_STATE_INPUT =
            Pattern.compile("name=\"jakarta\\.faces\\.ViewState\"[^>]*value=\"([^\"]+)\"");

    @Test
    void fullPost_fromAnExpiredView_redirectsToAFreshPage() {
        final var location = RestAssured.given()
                .redirects().follow(false)
                .multiPart("verifyUploadForm_SUBMIT", "1")
                .multiPart("jakarta.faces.ViewState", staleViewState())
                .multiPart("verifyUploadForm:btnVerifyUpload", "")
                .post("/verify.xhtml")
                .then().statusCode(302)
                .extract().header("Location");

        assertThat(location, endsWith("/verify.xhtml?expired=true"));
    }

    @Test
    void ajaxPost_fromAnExpiredView_redirectsToAFreshPage() {
        final var response = RestAssured.given()
                .header("Faces-Request", "partial/ajax")
                .contentType("application/x-www-form-urlencoded; charset=UTF-8")
                .formParam("verifyOptionsForm_SUBMIT", "1")
                .formParam("jakarta.faces.ViewState", staleViewState())
                .formParam("jakarta.faces.partial.ajax", "true")
                .formParam("jakarta.faces.source", "verifyOptionsForm:optionQuickCheck")
                .formParam("jakarta.faces.partial.execute", "verifyOptionsForm:optionQuickCheck")
                .formParam("jakarta.faces.partial.render", "verifyBody")
                .post("/verify.xhtml")
                .then().statusCode(200)
                .extract().asString();

        assertThat(response, containsString("<redirect url=\"/verify.xhtml?expired=true\""));
    }

    @Test
    void freshPage_afterExpiry_explainsWhatHappened() {
        final var page = RestAssured.given()
                .queryParam("expired", "true")
                .get("/verify.xhtml")
                .then().statusCode(200)
                .extract().asString();

        assertThat(page, containsString("verify-timed-out"));
        assertThat(page, containsString("This page timed out"));
    }

    @Test
    void freshPage_withoutExpiry_saysNothingAboutIt() {
        final var page = RestAssured.given()
                .get("/verify.xhtml")
                .then().statusCode(200)
                .extract().asString();

        assertThat(page, not(containsString("verify-timed-out")));
    }

    /**
     * A real view state from a page served in another session. Posted
     * without that session's cookie, the server can't restore it, as after
     * a timeout.
     */
    private static String staleViewState() {
        final var page = RestAssured.given().get("/verify.xhtml").then().statusCode(200).extract().asString();
        final Matcher matcher = VIEW_STATE_INPUT.matcher(page);
        assertThat("view state on the page", matcher.find(), is(true));
        return matcher.group(1);
    }
}
