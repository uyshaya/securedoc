package com.oppshan.securedoc.bean;

import com.oppshan.securedoc.common.I18n;
import com.oppshan.securedoc.dto.DocumentVerificationView;
import com.oppshan.securedoc.dto.DocumentVerificationView.Result;
import com.oppshan.securedoc.exception.BusinessException;
import com.oppshan.securedoc.service.VerificationService;
import jakarta.annotation.Nullable;
import jakarta.faces.view.ViewScoped;
import jakarta.inject.Inject;
import jakarta.inject.Named;
import org.jboss.logging.Logger;
import org.primefaces.model.file.UploadedFile;

import java.io.Serial;
import java.io.Serializable;
import java.util.EnumSet;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;

/**
 * Backs {@code /verify.xhtml}. Two cards, named after what the verifier
 * holds:
 * <ul>
 *     <li>Option A, Quick Check, for a printed copy: scanning the QR code
 *     with a phone opens the page with {@code ?token=}, checked on arrival
 *     ({@link #verifyByToken}); or the reference number
 *     ({@link #verifyByReference}); or a photo of the QR code
 *     ({@link #verifyQrImage}). All three check the copy SecureDoc stored,
 *     so their results carry the eye-match warning.</li>
 *     <li>Option B, Full Proof Check, for the PDF file: the upload itself is
 *     checked ({@link #verifyUpload}).</li>
 * </ul>
 * Holds the last result, or the notice that explains why there is none.
 */
@Named
@ViewScoped
public class VerifyBean implements Serializable {

    @Serial
    private static final long serialVersionUID = 1938472610593847261L;

    /**
     * Photos, screenshots and issued documents are all far smaller; Quarkus
     * refuses requests over 10 MB before they reach the bean.
     */
    static final long MAX_UPLOAD_BYTES = 5L * 1024 * 1024;

    private static final String RESULT_KEY_PREFIX = "verify.result.";
    private static final String NOTE_KEY_SUFFIX = ".note";
    private static final String UPLOAD_NOTE_KEY_SUFFIX = ".uploadNote";

    // Their lookup notes speak of the stored copy and comparing by eye; an upload needs neither.
    private static final Set<Result> RESULTS_WITH_UPLOAD_NOTE = EnumSet.of(Result.VALID, Result.UNSIGNED);

    private final VerificationService verificationService;
    private final I18n i18n;
    private final Logger logger;

    @Nullable
    private Option openOption;

    @Nullable
    private String token;

    @Nullable
    private String referenceNumber;

    @Nullable
    private transient UploadedFile qrImage;

    @Nullable
    private transient UploadedFile pdfFile;

    @Nullable
    private DocumentVerificationView verification;

    @Nullable
    private String notice;

    // Set from ?expired=true, where VerifyPageExpiryHandler sends a verifier whose page timed out.
    private boolean expired;

    private boolean timedOutNoticeShown;

    @Inject
    public VerifyBean(VerificationService verificationService, I18n i18n, Logger logger) {
        this.verificationService = verificationService;
        this.i18n = i18n;
        this.logger = logger;
    }

    protected VerifyBean() {
        this(null, null, null);
    }

    /**
     * The two cards on the page.
     */
    public enum Option {
        QUICK_CHECK,
        FULL_PROOF
    }

    public void openQuickCheck() {
        open(Option.QUICK_CHECK);
    }

    public void openFullProof() {
        open(Option.FULL_PROOF);
    }

    /**
     * Opening the other card clears the result, so an upload result never
     * shows under Quick Check or the other way round.
     */
    private void open(Option option) {
        if (openOption != option) {
            show(null, null);
        }
        openOption = option;
    }

    /**
     * The page's view action, run on the first request: explains a timed-out
     * page, then checks the token of a QR link.
     */
    public void arrive() {
        timedOutNoticeShown = expired;
        verifyByToken();
    }

    /**
     * Checks the token when the page was opened from a QR code. Without a
     * token, the page just shows the cards.
     */
    public void verifyByToken() {
        if (token == null || token.isBlank()) {
            return;
        }
        showLookup(verificationService.verifyByToken(token), "verify.token.notFound");
    }

    /**
     * Runs the check for {@link #referenceNumber}. Blank input never reaches
     * here -- the input is {@code required} on the page.
     */
    public void verifyByReference() {
        showLookup(verificationService.verifyByReference(referenceNumber), "verify.reference.notFound");
    }

    /**
     * Reads the QR code in the uploaded photo or screenshot and checks the
     * document it names.
     */
    public void verifyQrImage() {
        final var imageBytes = takeUpload(qrImage);
        qrImage = null;
        if (imageBytes == null) {
            return;
        }
        runRefusable(() -> showLookup(verificationService.verifyByQrImage(imageBytes), "verify.token.notFound"));
    }

    /**
     * The full proof check of the uploaded PDF.
     */
    public void verifyUpload() {
        final var pdfBytes = takeUpload(pdfFile);
        pdfFile = null;
        if (pdfBytes == null) {
            return;
        }
        runRefusable(() -> {
            final var result = verificationService.verifyUpload(pdfBytes);
            show(result.orElse(null), result.isPresent() ? null : i18n.get("verify.upload.noMatch"));
        });
    }

    /**
     * The upload's bytes, or null after showing why there are none. The
     * bytes are never kept past this request.
     */
    @Nullable
    private byte[] takeUpload(@Nullable UploadedFile upload) {
        if (upload == null || upload.getSize() == 0) {
            show(null, i18n.get("verify.upload.required"));
            return null;
        }
        if (upload.getSize() > MAX_UPLOAD_BYTES) {
            logger.debugf("Refused verifier upload of %d bytes", upload.getSize());
            show(null, i18n.get("verify.upload.tooLarge", MAX_UPLOAD_BYTES / (1024 * 1024)));
            return null;
        }
        try {
            return upload.getContent();
        } catch (RuntimeException readFailure) {
            logger.warnf(readFailure, "Couldn't read a verifier upload");
            show(null, i18n.get("verify.upload.readFailed"));
            return null;
        }
    }

    private void runRefusable(Runnable check) {
        try {
            check.run();
        } catch (BusinessException refusal) {
            show(null, i18n.get(refusal.getMessageCode().getValue(), refusal.getArguments()));
        }
    }

    private void showLookup(Optional<DocumentVerificationView> result, String notFoundKey) {
        show(result.orElse(null), result.isPresent() ? null : i18n.get(notFoundKey));
    }

    private void show(@Nullable DocumentVerificationView result, @Nullable String noticeText) {
        verification = result;
        notice = noticeText;
        timedOutNoticeShown = false;
    }

    /**
     * The badge text for the result, from {@code verify.result.<result>}.
     */
    @Nullable
    public String getResultLabel() {
        return resultMessage(result -> "");
    }

    /**
     * What the result means for the verifier, from
     * {@code verify.result.<result>.note}, or {@code .uploadNote} for an
     * upload where the lookup wording doesn't fit.
     */
    @Nullable
    public String getResultNote() {
        return resultMessage(result -> verification.isFileChecked() && RESULTS_WITH_UPLOAD_NOTE.contains(result)
                ? UPLOAD_NOTE_KEY_SUFFIX
                : NOTE_KEY_SUFFIX);
    }

    @Nullable
    private String resultMessage(Function<Result, String> suffixForResult) {
        if (verification == null || verification.getResult() == null) {
            return null;
        }
        final var result = verification.getResult();
        return i18n.get(RESULT_KEY_PREFIX + result.name().toLowerCase(Locale.ROOT) + suffixForResult.apply(result));
    }

    /**
     * True for a result that checked only SecureDoc's stored copy: the
     * verifier must still match the copy in hand by eye.
     */
    public boolean isEyeMatchNeeded() {
        return verification != null && !verification.isFileChecked();
    }

    public boolean isQuickCheckOpen() {
        return openOption == Option.QUICK_CHECK;
    }

    public boolean isFullProofOpen() {
        return openOption == Option.FULL_PROOF;
    }

    /**
     * True on a fresh page after the previous one timed out, until the
     * verifier does something.
     */
    public boolean isTimedOutNoticeShown() {
        return timedOutNoticeShown;
    }

    public boolean isExpired() {
        return expired;
    }

    public void setExpired(boolean expired) {
        this.expired = expired;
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
    public UploadedFile getQrImage() {
        return qrImage;
    }

    public void setQrImage(@Nullable UploadedFile qrImage) {
        this.qrImage = qrImage;
    }

    @Nullable
    public UploadedFile getPdfFile() {
        return pdfFile;
    }

    public void setPdfFile(@Nullable UploadedFile pdfFile) {
        this.pdfFile = pdfFile;
    }

    @Nullable
    public DocumentVerificationView getVerification() {
        return verification;
    }

    /**
     * Why there is no result: not found, no match, or a refused upload.
     */
    @Nullable
    public String getNotice() {
        return notice;
    }
}
