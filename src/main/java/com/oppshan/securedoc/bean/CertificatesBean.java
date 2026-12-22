package com.oppshan.securedoc.bean;

import com.oppshan.securedoc.common.I18n;
import com.oppshan.securedoc.exception.BusinessException;
import com.oppshan.securedoc.pki.api.CertificateStatus;
import com.oppshan.securedoc.pki.api.CertificateSummary;
import com.oppshan.securedoc.pki.api.PkiStatus;
import com.oppshan.securedoc.service.CertificateManagementService;
import jakarta.annotation.PostConstruct;
import jakarta.faces.application.FacesMessage;
import jakarta.faces.context.FacesContext;
import jakarta.faces.view.ViewScoped;
import jakarta.inject.Inject;
import jakarta.inject.Named;
import org.jboss.logging.Logger;

import java.io.Serial;
import java.io.Serializable;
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
 */
@Named
@ViewScoped
public class CertificatesBean implements Serializable {

    @Serial
    private static final long serialVersionUID = 5309712284617735190L;

    private final CertificateManagementService certificateManagementService;
    private final OrganizationBean organizationBean;
    private final I18n i18n;
    private final Logger logger;

    private PkiStatus status;

    @Inject
    public CertificatesBean(CertificateManagementService certificateManagementService,
                            OrganizationBean organizationBean,
                            I18n i18n,
                            Logger logger) {
        this.certificateManagementService = certificateManagementService;
        this.organizationBean = organizationBean;
        this.i18n = i18n;
        this.logger = logger;
    }

    protected CertificatesBean() {
        this(null, null, null, null);
    }

    public void setUpSigning() {
        attempt("set up signing",
                () -> certificateManagementService.setUpSigning(organizationBean.getActiveId()),
                "signing.setup.done");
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
     * The root can sign, and this organization has no signing certificate
     * yet.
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

    public String typeLabel(CertificateSummary certificate) {
        return i18n.get("certificates.type." + certificate.type().name().toLowerCase());
    }

    public String statusLabel(CertificateSummary certificate) {
        return i18n.get("certificates.status." + certificate.status().name().toLowerCase());
    }

    public boolean isValid(CertificateSummary certificate) {
        return certificate.status() == CertificateStatus.VALID;
    }

    @PostConstruct
    void init() {
        reload();
    }

    /**
     * Runs one owner action: reloads the status and shows
     * {@code successKey} when it works, or the error when it doesn't.
     */
    private void attempt(String actionDescription, Runnable action, String successKey) {
        final var organizationId = organizationBean.getActiveId();
        try {
            action.run();
        } catch (BusinessException businessException) {
            logger.debugf("Could not %s for organization %s: %s",
                    actionDescription, organizationId, businessException.getMessageCode());
            addMessage(FacesMessage.SEVERITY_ERROR, i18n.get(businessException.getMessageCode().getValue(),
                    businessException.getArguments()));
            reload();
            return;
        } catch (RuntimeException unexpected) {
            logger.errorf(unexpected, "Unexpected error trying to %s for organization %s",
                    actionDescription, organizationId);
            addMessage(FacesMessage.SEVERITY_ERROR, i18n.get("signing.action.failed"));
            reload();
            return;
        }

        reload();
        addMessage(FacesMessage.SEVERITY_INFO, i18n.get(successKey));
    }

    private void reload() {
        status = certificateManagementService.getStatus(organizationBean.getActiveId());
    }

    private static void addMessage(FacesMessage.Severity severity, String summary) {
        FacesContext.getCurrentInstance().addMessage(null, new FacesMessage(severity, summary, null));
    }
}
