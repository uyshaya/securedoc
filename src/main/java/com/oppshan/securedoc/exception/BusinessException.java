package com.oppshan.securedoc.exception;

import java.io.Serial;

/**
 * Business-rule failure surfaced from a service to the calling bean.
 * The exception carries a symbolic {@link MessageCode} plus optional
 * {@code arguments} -- the catching layer (typically a JSF bean) resolves
 * the localized message via
 * {@link com.oppshan.securedoc.common.I18n#get(String, Object...)} using
 * {@code messageCode.getValue()} and {@link #getArguments()}.
 *
 * <p>Constructors are {@code protected}; callers go through the static
 * factory methods named after the business event
 * (e.g. {@link #unknownOrganization(Object)}).
 */
public class BusinessException extends RuntimeException {

    @Serial
    private static final long serialVersionUID = 1L;

    private final MessageCode messageCode;
    private final Object[] arguments;

    protected BusinessException(MessageCode messageCode, Object... arguments) {
        super(messageCode.getValue());
        this.messageCode = messageCode;
        this.arguments = arguments == null ? new Object[0] : arguments;
    }

    protected BusinessException(MessageCode messageCode, Throwable cause, Object... arguments) {
        super(messageCode.getValue(), cause);
        this.messageCode = messageCode;
        this.arguments = arguments == null ? new Object[0] : arguments;
    }

    // -- Auth -----------------------------------------------------

    public static BusinessException emailOrPasswordRequired() {
        return new BusinessException(MessageCode.AUTH_EMAIL_OR_PASSWORD_REQUIRED);
    }

    public static BusinessException emailOrPasswordInvalid() {
        return new BusinessException(MessageCode.AUTH_EMAIL_OR_PASSWORD_INVALID);
    }

    public static BusinessException accountInactive(Object orgLabel) {
        return new BusinessException(MessageCode.AUTH_ACCOUNT_INACTIVE, orgLabel);
    }

    public static BusinessException sessionExpired() {
        return new BusinessException(MessageCode.AUTH_SESSION_EXPIRED);
    }

    public static BusinessException otpInvalidOrExpired() {
        return new BusinessException(MessageCode.AUTH_OTP_INVALID_OR_EXPIRED);
    }

    public static BusinessException accountNoLongerExists() {
        return new BusinessException(MessageCode.AUTH_ACCOUNT_NO_LONGER_EXISTS);
    }

    // -- Registration --------------------------------------------

    public static BusinessException allFieldsRequired() {
        return new BusinessException(MessageCode.REGISTER_ALL_FIELDS_REQUIRED);
    }

    public static BusinessException selectOrganization(Object orgLabel) {
        return new BusinessException(MessageCode.REGISTER_SELECT_ORGANIZATION, orgLabel);
    }

    public static BusinessException passwordsDoNotMatch() {
        return new BusinessException(MessageCode.REGISTER_PASSWORDS_DO_NOT_MATCH);
    }

    public static BusinessException passwordTooShort(int minimumLength) {
        return new BusinessException(MessageCode.REGISTER_PASSWORD_TOO_SHORT, minimumLength);
    }

    public static BusinessException emailTaken(Object orgLabel) {
        return new BusinessException(MessageCode.REGISTER_EMAIL_TAKEN, orgLabel);
    }

    public static BusinessException createAccountFailed(Throwable cause, Object detail) {
        return new BusinessException(MessageCode.REGISTER_CREATE_FAILED, cause, detail);
    }

    // -- Unknown-organization / unknown-template (services) -----
    //
    // Both throw sites currently share {@code template.unknown.organization}
    // (and a re-used variant for "unknown template" since messages.properties
    // is being edited by a parallel agent during this sweep). When that
    // settles, callers should split these into dedicated keys.

    public static BusinessException unknownOrganization(Object organizationId) {
        return new BusinessException(MessageCode.TEMPLATE_UNKNOWN_ORGANIZATION, organizationId);
    }

    public static BusinessException unknownTemplate(Object templateId) {
        return new BusinessException(MessageCode.TEMPLATE_UNKNOWN_ORGANIZATION, templateId);
    }

    // -- Staff management ----------------------------------------

    public static BusinessException staffDeleteFailed(Throwable cause, Object staffName) {
        return new BusinessException(MessageCode.STAFF_DELETE_FAILED, cause, staffName);
    }

    public static BusinessException lastActiveAdmin(Object staffName) {
        return new BusinessException(MessageCode.STAFF_LAST_ACTIVE_ADMIN, staffName);
    }

    public static BusinessException ownerProtected(Object staffName) {
        return new BusinessException(MessageCode.STAFF_OWNER_PROTECTED, staffName);
    }

    public static BusinessException ownerRoleNotAssignable() {
        return new BusinessException(MessageCode.STAFF_OWNER_ROLE_NOT_ASSIGNABLE);
    }

    public static BusinessException ownershipTransferNotOwner() {
        return new BusinessException(MessageCode.STAFF_OWNERSHIP_TRANSFER_NOT_OWNER);
    }

    public static BusinessException ownershipTransferInvalidTarget() {
        return new BusinessException(MessageCode.STAFF_OWNERSHIP_TRANSFER_INVALID_TARGET);
    }

    // -- Document signing ----------------------------------------

    /**
     * A refusal from the pki module, mapped to one of the
     * {@code SIGNING_*} codes.
     */
    public static BusinessException signingRefused(MessageCode messageCode, Throwable cause) {
        return new BusinessException(messageCode, cause);
    }

    // -- Revocation ----------------------------------------------

    public static BusinessException revocationReferenceRequired() {
        return new BusinessException(MessageCode.REVOCATION_REFERENCE_REQUIRED);
    }

    /**
     * No document with that reference in the owner's organization.
     */
    public static BusinessException revocationDocumentNotFound(Object referenceNumber) {
        return new BusinessException(MessageCode.REVOCATION_DOCUMENT_NOT_FOUND, referenceNumber);
    }

    /**
     * The document was issued before signing existed, so it has no leaf to
     * revoke.
     */
    public static BusinessException revocationDocumentUnsigned(Object referenceNumber) {
        return new BusinessException(MessageCode.REVOCATION_DOCUMENT_UNSIGNED, referenceNumber);
    }

    /**
     * The organization has no usable signing certificate to report
     * compromised.
     */
    public static BusinessException revocationNotSetUp() {
        return new BusinessException(MessageCode.REVOCATION_NOT_SET_UP);
    }

    public static BusinessException revocationNoteTooLong(int maxLength) {
        return new BusinessException(MessageCode.REVOCATION_NOTE_TOO_LONG, maxLength);
    }

    /**
     * A refusal from the pki module, mapped to one of the
     * {@code REVOCATION_*} codes.
     */
    public static BusinessException revocationRefused(MessageCode messageCode, Throwable cause) {
        return new BusinessException(messageCode, cause);
    }

    // -- Document issuance ---------------------------------------

    /**
     * The document couldn't be rendered from its template, so nothing was
     * issued.
     */
    public static BusinessException documentRenderFailed(Object referenceNumber) {
        return new BusinessException(MessageCode.DOCUMENT_RENDER_FAILED, referenceNumber);
    }

    public static BusinessException documentRenderFailed(Throwable cause, Object referenceNumber) {
        return new BusinessException(MessageCode.DOCUMENT_RENDER_FAILED, cause, referenceNumber);
    }

    // -- Verifier portal ------------------------------------------

    /**
     * The uploaded image isn't a JPEG or PNG ImageIO can read, or is too
     * large to decode.
     */
    public static BusinessException qrImageUnreadable() {
        return new BusinessException(MessageCode.VERIFICATION_QR_UNREADABLE);
    }

    /**
     * The image holds no readable QR code.
     */
    public static BusinessException qrCodeNotFound() {
        return new BusinessException(MessageCode.VERIFICATION_QR_NOT_FOUND);
    }

    /**
     * The QR code doesn't hold a link to this server's verifier portal with
     * a token.
     */
    public static BusinessException qrCodeNotSecureDoc() {
        return new BusinessException(MessageCode.VERIFICATION_QR_NOT_SECUREDOC);
    }

    /**
     * The uploaded file doesn't start with a PDF header.
     */
    public static BusinessException uploadNotPdf() {
        return new BusinessException(MessageCode.VERIFICATION_UPLOAD_NOT_PDF);
    }

    // -- Template management -------------------------------------

    public static BusinessException templateUploadNoActiveOrganization() {
        return new BusinessException(MessageCode.TEMPLATE_UPLOAD_NO_ACTIVE_ORGANIZATION);
    }

    public static BusinessException templateUploadNameRequired() {
        return new BusinessException(MessageCode.TEMPLATE_UPLOAD_NAME_REQUIRED);
    }

    public static BusinessException templateUploadDocTypeRequired() {
        return new BusinessException(MessageCode.TEMPLATE_UPLOAD_DOCTYPE_REQUIRED);
    }

    public static BusinessException templateUploadFileRequired() {
        return new BusinessException(MessageCode.TEMPLATE_UPLOAD_FILE_REQUIRED);
    }

    public static BusinessException templateUploadReadFailed(Throwable cause, Object detail) {
        return new BusinessException(MessageCode.TEMPLATE_UPLOAD_READ_FAILED, cause, detail);
    }

    public static BusinessException templateUploadUnsupportedFormat() {
        return new BusinessException(MessageCode.TEMPLATE_UPLOAD_UNSUPPORTED_FORMAT);
    }

    public static BusinessException templateUploadUnreadableDocx() {
        return new BusinessException(MessageCode.TEMPLATE_UPLOAD_UNREADABLE_DOCX);
    }

    public static BusinessException templateUploadNoMarkers(Object tokenVocabulary) {
        return new BusinessException(MessageCode.TEMPLATE_UPLOAD_NO_MARKERS, tokenVocabulary);
    }

    public static BusinessException templateUploadUnknownMarkers(Object unknownTokens, Object tokenVocabulary) {
        return new BusinessException(MessageCode.TEMPLATE_UPLOAD_UNKNOWN_MARKERS, unknownTokens, tokenVocabulary);
    }

    public static BusinessException templateUploadSaveFailed(Throwable cause, Object detail) {
        return new BusinessException(MessageCode.TEMPLATE_UPLOAD_SAVE_FAILED, cause, detail);
    }

    public static BusinessException templateDeleteFailed(Throwable cause, Object templateName, Object detail) {
        return new BusinessException(MessageCode.TEMPLATE_DELETE_FAILED, cause, templateName, detail);
    }

    public static BusinessException templatePreviewIdMissing() {
        return new BusinessException(MessageCode.TEMPLATE_PREVIEW_ID_MISSING);
    }

    public static BusinessException templatePreviewIdInvalid() {
        return new BusinessException(MessageCode.TEMPLATE_PREVIEW_ID_INVALID);
    }

    // -- Resident request flow -----------------------------------

    public static BusinessException landingCertificateRequired() {
        return new BusinessException(MessageCode.REQUEST_LANDING_CERTIFICATE_REQUIRED);
    }

    public static BusinessException requestEmailRequired() {
        return new BusinessException(MessageCode.REQUEST_EMAIL_REQUIRED);
    }

    public static BusinessException requestEmailInvalid() {
        return new BusinessException(MessageCode.REQUEST_EMAIL_INVALID);
    }

    public static BusinessException requestEmailSendFailed(Throwable cause, Object detail) {
        return new BusinessException(MessageCode.REQUEST_EMAIL_SEND_FAILED, cause, detail);
    }

    public static BusinessException requestOtpSessionExpired() {
        return new BusinessException(MessageCode.REQUEST_OTP_SESSION_EXPIRED);
    }

    public static BusinessException requestOtpRequired() {
        return new BusinessException(MessageCode.REQUEST_OTP_REQUIRED);
    }

    public static BusinessException requestOtpInvalidOrExpired() {
        return new BusinessException(MessageCode.REQUEST_OTP_INVALID_OR_EXPIRED);
    }

    public static BusinessException requestDetailsRequiredMissing() {
        return new BusinessException(MessageCode.REQUEST_DETAILS_REQUIRED_MISSING);
    }

    public static BusinessException requestDetailsOtherPurposeRequired() {
        return new BusinessException(MessageCode.REQUEST_DETAILS_OTHER_PURPOSE_REQUIRED);
    }

    public static BusinessException requestSubmitFailed(Throwable cause, Object detail) {
        return new BusinessException(MessageCode.REQUEST_SUBMIT_FAILED, cause, detail);
    }

    public MessageCode getMessageCode() {
        return messageCode;
    }

    public Object[] getArguments() {
        return arguments;
    }
}
