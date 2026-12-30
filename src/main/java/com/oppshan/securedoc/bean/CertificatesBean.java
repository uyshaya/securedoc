package com.oppshan.securedoc.bean;

import com.oppshan.securedoc.common.I18n;
import com.oppshan.securedoc.dto.CompromiseReportCreate;
import com.oppshan.securedoc.dto.DocumentRevocationCreate;
import com.oppshan.securedoc.dto.RevocableDocumentView;
import com.oppshan.securedoc.dto.RevokedCertificateView;
import com.oppshan.securedoc.exception.BusinessException;
import com.oppshan.securedoc.pki.api.CertificateStatus;
import com.oppshan.securedoc.pki.api.CertificateSummary;
import com.oppshan.securedoc.pki.api.PkiStatus;
import com.oppshan.securedoc.service.CertificateManagementService;
import com.oppshan.securedoc.service.RevocationService;
import jakarta.annotation.Nullable;
import jakarta.annotation.PostConstruct;
import jakarta.faces.application.FacesMessage;
import jakarta.faces.context.FacesContext;
import jakarta.faces.view.ViewScoped;
import jakarta.inject.Inject;
import jakarta.inject.Named;
import jakarta.servlet.http.HttpServletRequest;
import org.jboss.logging.Logger;

import java.io.Serial;
import java.io.Serializable;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Objects;
import java.util.stream.Stream;

/**
 * Backs /admin/certificates/certificates.xhtml, the owner's signing page.
 * Owner-only -- enforced by {@code AdminAuthFilter} for the
 * /admin/certificates/* path prefix.
 *
 * <p>"Set up signing" gives the organization its signing certificate,
 * signed straight away by the SecureDoc root; the page then lists the chain.
 * The owner can revoke one issued document, found by its reference number,
 * or report the signing key compromised. Revoked documents are listed under
 * the search; revoked issuing certificates under the chain.
 *
 * <p>Form inputs bind to plain fields with {@code void} setters (EL can't
 * write to the fluent DTOs), copied into the DTOs on submit.
 */
@Named
@ViewScoped
public class CertificatesBean implements Serializable {

    /**
     * The compromise time is entered in Philippine time, where every
     * SecureDoc organization is.
     */
    static final ZoneId PHILIPPINE_TIME = ZoneId.of("Asia/Manila");

    @Serial
    private static final long serialVersionUID = 5309712284617735190L;

    private final CertificateManagementService certificateManagementService;
    private final RevocationService revocationService;
    private final OrganizationBean organizationBean;
    private final AdminAuthBean adminAuthBean;
    private final I18n i18n;
    private final Logger logger;

    private PkiStatus status;
    private List<RevokedCertificateView> revokedCertificates = List.of();
    private List<CertificateSummary> intermediates = List.of();

    @Nullable
    private String referenceNumber;

    @Nullable
    private RevocableDocumentView foundDocument;

    @Nullable
    private String revokeNote;

    @Nullable
    private LocalDateTime compromisedSince;

    @Nullable
    private String compromiseNote;

    @Inject
    public CertificatesBean(CertificateManagementService certificateManagementService,
                            RevocationService revocationService,
                            OrganizationBean organizationBean,
                            AdminAuthBean adminAuthBean,
                            I18n i18n,
                            Logger logger) {
        this.certificateManagementService = certificateManagementService;
        this.revocationService = revocationService;
        this.organizationBean = organizationBean;
        this.adminAuthBean = adminAuthBean;
        this.i18n = i18n;
        this.logger = logger;
    }

    protected CertificatesBean() {
        this(null, null, null, null, null, null);
    }

    public void setUpSigning() {
        attempt("set up signing",
                () -> certificateManagementService.setUpSigning(organizationBean.getActiveId()),
                "signing.setup.done");
    }

    /**
     * Looks up the document to revoke. A refusal clears any earlier result.
     */
    public void findDocument() {
        foundDocument = null;
        attempt("find a document to revoke",
                () -> foundDocument = revocationService.findDocument(organizationBean.getActiveId(), referenceNumber),
                null);
    }

    /**
     * Revokes the document found by {@link #findDocument}, after the owner
     * confirmed it.
     */
    public void revokeDocument() {
        if (foundDocument == null) {
            return;
        }
        final var documentRevocationCreate = new DocumentRevocationCreate()
                .setOrganizationId(organizationBean.getActiveId())
                .setReferenceNumber(foundDocument.getReferenceNumber())
                .setNote(revokeNote)
                .setActorId(adminAuthBean.getAuthenticatedId())
                .setActorRole(adminAuthBean.getRole())
                .setIpAddress(clientAddress());
        if (attempt("revoke a document",
                () -> foundDocument = revocationService.revokeDocument(documentRevocationCreate),
                "certificates.revoke.done")) {
            revokeNote = null;
        }
    }

    /**
     * Clears the search, so another document can be looked up.
     */
    public void clearDocument() {
        referenceNumber = null;
        foundDocument = null;
        revokeNote = null;
    }

    /**
     * Revokes the organization's signing certificate for key compromise,
     * after the owner confirmed it.
     */
    public void reportCompromise() {
        if (compromisedSince == null) {
            addMessage(FacesMessage.SEVERITY_ERROR, i18n.get("certificates.compromise.time.required"));
            return;
        }
        final var compromiseReportCreate = new CompromiseReportCreate()
                .setOrganizationId(organizationBean.getActiveId())
                .setCompromisedAt(compromisedSince.atZone(PHILIPPINE_TIME).toInstant())
                .setNote(compromiseNote)
                .setActorId(adminAuthBean.getAuthenticatedId())
                .setActorRole(adminAuthBean.getRole())
                .setIpAddress(clientAddress());
        if (attempt("report the signing key compromised",
                () -> revocationService.reportCompromise(compromiseReportCreate),
                "certificates.compromise.done")) {
            compromisedSince = null;
            compromiseNote = null;
        }
    }

    public PkiStatus getStatus() {
        return status;
    }

    // Plain getters for the page: EL reads a record's components, not its
    // other methods, so #{...status.setUp} would not resolve.

    public boolean isRootConfigured() {
        return status != null && status.isRootConfigured();
    }

    public boolean isSetUp() {
        return status != null && status.isSetUp();
    }

    /**
     * The root can sign, and this organization has no usable signing
     * certificate.
     */
    public boolean isReadyToSetUp() {
        return isRootConfigured() && !isSetUp();
    }

    /**
     * Root then intermediate, for the signing-chain table.
     */
    public List<CertificateSummary> getChain() {
        if (status == null || !status.isSetUp()) {
            return List.of();
        }

        return Stream.of(status.root(), status.intermediate())
                .filter(Objects::nonNull)
                .toList();
    }

    /**
     * Revoked documents (their leaves), most recently revoked first.
     */
    public List<RevokedCertificateView> getRevokedDocuments() {
        return revokedCertificates.stream()
                .filter(revokedCertificate -> !revokedCertificate.isIssuingCertificate())
                .toList();
    }

    /**
     * Issuing certificates revoked for key compromise, most recently
     * revoked first.
     */
    public List<RevokedCertificateView> getRevokedIssuingCertificates() {
        return revokedCertificates.stream()
                .filter(RevokedCertificateView::isIssuingCertificate)
                .toList();
    }

    /**
     * Issuing certificates that no longer sign and weren't revoked: retired
     * by a renewal, or expired. Newest first.
     */
    public List<CertificateSummary> getEarlierIssuingCertificates() {
        final var currentId = status == null || status.intermediate() == null ? null : status.intermediate().id();
        return intermediates.stream()
                .filter(intermediate -> !intermediate.id().equals(currentId))
                .filter(intermediate -> intermediate.revocation() == null)
                .toList();
    }

    /**
     * Its validity has ended.
     */
    public boolean hasExpired(CertificateSummary certificate) {
        return certificate.notAfter().isBefore(Instant.now());
    }

    public boolean isDocumentFound() {
        return foundDocument != null;
    }

    /**
     * The found document can still be revoked.
     */
    public boolean isDocumentRevocable() {
        return foundDocument != null && !foundDocument.isRevoked();
    }

    public String typeLabel(CertificateSummary certificate) {
        return i18n.get("certificates.type." + certificate.type().name().toLowerCase());
    }

    public String statusLabel(CertificateSummary certificate) {
        return i18n.get("certificates.status." + certificate.status().name().toLowerCase());
    }

    public String reasonLabel(RevokedCertificateView revokedCertificate) {
        return i18n.get("certificates.reason." + revokedCertificate.getReason().name().toLowerCase());
    }

    public boolean isValid(CertificateSummary certificate) {
        return certificate.status() == CertificateStatus.VALID;
    }

    @Nullable
    public RevocableDocumentView getFoundDocument() {
        return foundDocument;
    }

    @Nullable
    public String getReferenceNumber() {
        return referenceNumber;
    }

    public void setReferenceNumber(@Nullable String referenceNumber) {
        this.referenceNumber = referenceNumber;
    }

    @Nullable
    public String getRevokeNote() {
        return revokeNote;
    }

    public void setRevokeNote(@Nullable String revokeNote) {
        this.revokeNote = revokeNote;
    }

    @Nullable
    public LocalDateTime getCompromisedSince() {
        return compromisedSince;
    }

    public void setCompromisedSince(@Nullable LocalDateTime compromisedSince) {
        this.compromisedSince = compromisedSince;
    }

    @Nullable
    public String getCompromiseNote() {
        return compromiseNote;
    }

    public void setCompromiseNote(@Nullable String compromiseNote) {
        this.compromiseNote = compromiseNote;
    }

    /**
     * The longest note the service accepts, for the page's character limit.
     */
    public int getMaxNoteLength() {
        return RevocationService.MAX_NOTE_LENGTH;
    }

    @PostConstruct
    void init() {
        reload();
    }

    /**
     * Runs one owner action, then reloads the page's data. Shows
     * {@code successKey} (when given) if it works, or the error if it
     * doesn't.
     *
     * @return true when the action worked
     */
    private boolean attempt(String actionDescription, Runnable action, @Nullable String successKey) {
        final var organizationId = organizationBean.getActiveId();
        try {
            action.run();
        } catch (BusinessException businessException) {
            logger.debugf("Could not %s for organization %s: %s",
                    actionDescription, organizationId, businessException.getMessageCode());
            addMessage(FacesMessage.SEVERITY_ERROR, i18n.get(businessException.getMessageCode().getValue(),
                    businessException.getArguments()));
            reload();
            return false;
        } catch (RuntimeException unexpected) {
            logger.errorf(unexpected, "Unexpected error trying to %s for organization %s",
                    actionDescription, organizationId);
            addMessage(FacesMessage.SEVERITY_ERROR, i18n.get("signing.action.failed"));
            reload();
            return false;
        }

        reload();
        if (successKey != null) {
            addMessage(FacesMessage.SEVERITY_INFO, i18n.get(successKey));
        }
        return true;
    }

    private void reload() {
        final var organizationId = organizationBean.getActiveId();
        status = certificateManagementService.getStatus(organizationId);
        revokedCertificates = revocationService.revokedCertificates(organizationId);
        intermediates = certificateManagementService.getIntermediates(organizationId);
    }

    /**
     * The client's address for the audit log; the proxy settings in
     * {@code application.properties} make it the real client's.
     */
    @Nullable
    private static String clientAddress() {
        final var request = FacesContext.getCurrentInstance().getExternalContext().getRequest();
        return request instanceof HttpServletRequest httpRequest ? httpRequest.getRemoteAddr() : null;
    }

    private static void addMessage(FacesMessage.Severity severity, String summary) {
        FacesContext.getCurrentInstance().addMessage(null, new FacesMessage(severity, summary, null));
    }
}
