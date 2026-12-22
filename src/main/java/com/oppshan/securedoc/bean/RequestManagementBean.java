package com.oppshan.securedoc.bean;

import com.oppshan.securedoc.common.I18n;
import com.oppshan.securedoc.dto.RequestAdminView;
import com.oppshan.securedoc.dto.RequestDetailView;
import com.oppshan.securedoc.dto.ResidentView;
import com.oppshan.securedoc.exception.BusinessException;
import com.oppshan.securedoc.model.DocumentTemplate;
import com.oppshan.securedoc.model.Request;
import com.oppshan.securedoc.service.DocumentService;
import com.oppshan.securedoc.service.RequestService;
import com.oppshan.securedoc.service.ResidentDirectoryService;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.Nullable;
import jakarta.faces.application.FacesMessage;
import jakarta.faces.context.FacesContext;
import jakarta.faces.model.SelectItem;
import jakarta.faces.view.ViewScoped;
import jakarta.inject.Inject;
import jakarta.inject.Named;

import java.io.Serial;
import java.io.Serializable;
import java.util.Arrays;
import java.util.List;

/**
 * Backs /admin/requests.xhtml: loads requests for the active
 * organization, exposes filter options for the DataTable, and holds
 * the detail-sidebar state ({@link #selectedRequest},
 * {@link #rejectNote}).
 */
@Named
@ViewScoped
public class RequestManagementBean implements Serializable {

    @Serial
    private static final long serialVersionUID = 8273619482736182937L;

    static final String REJECT_NOTE_CLIENT_ID = "detailForm:rejectNote";

    static final String APPROVE_CLIENT_ID = "detailForm:approve";

    @Inject
    RequestService service;

    @Inject
    I18n i18n;

    @Inject
    DocumentService documentService;

    @Inject
    ResidentDirectoryService residentDirectoryService;

    @Inject
    OrganizationBean organizationBean;

    @Inject
    AdminAuthBean adminAuthBean;

    private List<RequestAdminView> requestList;

    @Nullable
    private RequestDetailView selectedRequest;

    @Nullable
    private ResidentView matchedResident;

    @Nullable
    private String rejectNote;

    @PostConstruct
    void init() {
        requestList = service.listForOrganization(organizationBean.getActiveId());
    }

    public List<SelectItem> getStatusOptions() {
        return Arrays.stream(Request.Status.values())
                .map(status -> new SelectItem(status, status.getLabel()))
                .toList();
    }

    public List<SelectItem> getDocTypeOptions() {
        return Arrays.stream(DocumentTemplate.DocType.values())
                .map(type -> new SelectItem(type, type.getLabel()))
                .toList();
    }

    public List<RequestAdminView> getRequestList() {
        return requestList;
    }

    /**
     * Loads the detail projection for {@code row} and populates
     * {@link #selectedRequest} so the sidebar can render. Called from
     * the per-row "view" command button on the requests table.
     */
    public void loadDetail(RequestAdminView row) {
        if (row == null || row.getId() == null) {
            return;
        }
        selectedRequest = service.getDetail(row.getId(), organizationBean.getActiveId()).orElse(null);
        matchedResident = selectedRequest == null
                ? null
                : residentDirectoryService.findMatchForRequester(
                        organizationBean.getActiveId(),
                        selectedRequest.getFirstName(),
                        selectedRequest.getLastName(),
                        selectedRequest.getDateOfBirth())
                .orElse(null);
        rejectNote = null;
    }

    public void closeDetail() {
        selectedRequest = null;
        matchedResident = null;
        rejectNote = null;
    }

    /**
     * Approves the selected request: renders the PDF from the request's
     * template, stamps its verification QR code, signs it, persists a
     * {@code document} row tied 1:1 to the request, stamps
     * {@code processed_by} with the acting admin, and flips the request to
     * COMPLETED. All in one transaction inside
     * {@link DocumentService#issueForRequest}, so the table never reflects
     * a half-issued state.
     *
     * <p>When issuing is refused (the template doesn't render, signing
     * isn't set up or isn't working), the reason is attached to the
     * Approve button and validation is flagged failed, so the sidebar's
     * {@code oncomplete} keeps it open on the still-pending request.
     */
    public void approve() {
        if (selectedRequest == null) {
            return;
        }
        try {
            final var issued = documentService.issueForRequest(
                    selectedRequest.getId(),
                    organizationBean.getActiveId(),
                    adminAuthBean.getAuthenticatedId());
            if (issued) {
                requestList = service.listForOrganization(organizationBean.getActiveId());
            }
            closeDetail();
        } catch (BusinessException businessException) {
            showApproveRefusal(businessException);
        }
    }

    private void showApproveRefusal(BusinessException businessException) {
        final var facesContext = FacesContext.getCurrentInstance();
        facesContext.addMessage(APPROVE_CLIENT_ID, new FacesMessage(
                FacesMessage.SEVERITY_ERROR,
                i18n.get(businessException.getMessageCode().getValue(), businessException.getArguments()),
                null));
        facesContext.validationFailed();
    }

    /**
     * Rejects the selected request: stores {@link #rejectNote} as
     * {@code request_note}, stamps {@code processed_by}, flips the request
     * to REJECTED, and emails the resident with the note in the body.
     * See {@link RequestService#rejectRequest}.
     *
     * <p>The note is required because it is the reason the resident reads
     * in the email. A blank note attaches an error to the textarea and
     * flags validation failed so the sidebar's {@code oncomplete} keeps it
     * open.
     */
    public void reject() {
        if (selectedRequest == null) {
            return;
        }
        if (rejectNote == null || rejectNote.isBlank()) {
            final var facesContext = FacesContext.getCurrentInstance();
            facesContext.addMessage(REJECT_NOTE_CLIENT_ID, new FacesMessage(
                    FacesMessage.SEVERITY_ERROR,
                    i18n.get("admin.requests.detail.rejectNote.required"),
                    null));
            facesContext.validationFailed();
            return;
        }
        final var rejected = service.rejectRequest(
                selectedRequest.getId(),
                organizationBean.getActiveId(),
                adminAuthBean.getAuthenticatedId(),
                rejectNote);
        if (rejected) {
            requestList = service.listForOrganization(organizationBean.getActiveId());
        }
        closeDetail();
    }

    @Nullable
    public RequestDetailView getSelectedRequest() {
        return selectedRequest;
    }

    @Nullable
    public ResidentView getMatchedResident() {
        return matchedResident;
    }

    public boolean isMasterlistMatched() {
        return matchedResident != null;
    }

    public boolean isDetailVisible() {
        return selectedRequest != null;
    }

    public void setDetailVisible(boolean visible) {
        if (!visible) {
            closeDetail();
        }
    }

    @Nullable
    public String getRejectNote() {
        return rejectNote;
    }

    public void setRejectNote(@Nullable String rejectNote) {
        this.rejectNote = rejectNote;
    }
}
