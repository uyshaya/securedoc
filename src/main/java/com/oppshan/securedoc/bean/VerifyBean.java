package com.oppshan.securedoc.bean;

import com.oppshan.securedoc.common.I18n;
import com.oppshan.securedoc.dto.DocumentVerificationView;
import com.oppshan.securedoc.service.VerificationService;
import jakarta.annotation.Nullable;
import jakarta.faces.view.ViewScoped;
import jakarta.inject.Inject;
import jakarta.inject.Named;

import java.io.Serial;
import java.io.Serializable;
import java.util.Locale;

/**
 * Backs {@code /verify.xhtml}. A scanned QR code opens the page with
 * {@code ?token=}, checked on arrival ({@link #verifyByToken}); the
 * reference-number form runs the same checks ({@link #verifyByReference}).
 * Holds the last result; the page renders the result card or the
 * not-found notice from it.
 */
@Named
@ViewScoped
public class VerifyBean implements Serializable {

    @Serial
    private static final long serialVersionUID = 1938472610593847261L;

    private static final String RESULT_KEY_PREFIX = "verify.result.";
    private static final String NOTE_KEY_SUFFIX = ".note";

    private final VerificationService verificationService;
    private final I18n i18n;

    @Nullable
    private String token;

    @Nullable
    private String referenceNumber;

    @Nullable
    private DocumentVerificationView verification;

    private boolean notFound;

    @Inject
    public VerifyBean(VerificationService verificationService, I18n i18n) {
        this.verificationService = verificationService;
        this.i18n = i18n;
    }

    protected VerifyBean() {
        this(null, null);
    }

    /**
     * Runs on the first request when the page was opened with a token.
     * Without one, the page just shows the form.
     */
    public void verifyByToken() {
        if (token == null || token.isBlank()) {
            return;
        }
        show(verificationService.verifyByToken(token).orElse(null));
    }

    /**
     * Runs the check for {@link #referenceNumber}. Blank input never reaches
     * here -- the input is {@code required} on the page.
     */
    public void verifyByReference() {
        show(verificationService.verifyByReference(referenceNumber).orElse(null));
    }

    private void show(@Nullable DocumentVerificationView result) {
        verification = result;
        notFound = result == null;
    }

    /**
     * The badge text for the result, from {@code verify.result.<result>}.
     */
    @Nullable
    public String getResultLabel() {
        return resultMessage("");
    }

    /**
     * What the result means for the verifier, from
     * {@code verify.result.<result>.note}.
     */
    @Nullable
    public String getResultNote() {
        return resultMessage(NOTE_KEY_SUFFIX);
    }

    @Nullable
    private String resultMessage(String suffix) {
        if (verification == null || verification.getResult() == null) {
            return null;
        }
        final var result = verification.getResult().name().toLowerCase(Locale.ROOT);
        return i18n.get(RESULT_KEY_PREFIX + result + suffix);
    }

    @Nullable
    public String getToken() {
        return token;
    }

    public void setToken(@Nullable String token) {
        this.token = token;
    }

    @Nullable
    public String getReferenceNumber() {
        return referenceNumber;
    }

    public void setReferenceNumber(@Nullable String referenceNumber) {
        this.referenceNumber = referenceNumber;
    }

    @Nullable
    public DocumentVerificationView getVerification() {
        return verification;
    }

    public boolean isNotFound() {
        return notFound;
    }
}
