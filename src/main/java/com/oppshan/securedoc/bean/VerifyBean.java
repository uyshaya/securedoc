package com.oppshan.securedoc.bean;

import com.oppshan.securedoc.dto.DocumentVerificationView;
import com.oppshan.securedoc.service.VerificationService;
import jakarta.annotation.Nullable;
import jakarta.faces.view.ViewScoped;
import jakarta.inject.Inject;
import jakarta.inject.Named;

import java.io.Serial;
import java.io.Serializable;

/**
 * Backs the reference-number form on {@code /verify.xhtml}. Holds the
 * typed reference and the last verification result; the page renders the
 * result card or the not-found notice from them.
 */
@Named
@ViewScoped
public class VerifyBean implements Serializable {

    @Serial
    private static final long serialVersionUID = 1938472610593847261L;

    @Inject
    VerificationService verificationService;

    @Nullable
    private String referenceNumber;

    @Nullable
    private DocumentVerificationView verification;

    private boolean notFound;

    /**
     * Runs the check for {@link #referenceNumber}. Blank input never reaches
     * here -- the input is {@code required} on the page.
     */
    public void verifyByReference() {
        verification = verificationService.verifyByReference(referenceNumber).orElse(null);
        notFound = verification == null;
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
