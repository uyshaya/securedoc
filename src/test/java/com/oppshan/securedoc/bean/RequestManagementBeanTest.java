package com.oppshan.securedoc.bean;

import com.oppshan.securedoc.common.I18n;
import com.oppshan.securedoc.dto.RequestAdminView;
import com.oppshan.securedoc.dto.RequestDetailView;
import com.oppshan.securedoc.exception.BusinessException;
import com.oppshan.securedoc.exception.MessageCode;
import com.oppshan.securedoc.service.DocumentService;
import com.oppshan.securedoc.service.RequestService;
import com.oppshan.securedoc.service.ResidentDirectoryService;
import jakarta.faces.application.FacesMessage;
import jakarta.faces.context.FacesContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.MockedStatic;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.notNullValue;
import static org.hamcrest.Matchers.nullValue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class RequestManagementBeanTest {

    @Mock
    private RequestService requestService;

    @Mock
    private ResidentDirectoryService residentDirectoryService;

    @Mock
    private DocumentService documentService;

    @Mock
    private OrganizationBean organizationBean;

    @Mock
    private AdminAuthBean adminAuthBean;

    @Mock
    private I18n i18n;

    @Mock
    private FacesContext facesContext;

    private RequestManagementBean bean;
    private MockedStatic<FacesContext> facesContextMock;
    private UUID activeOrgId;
    private UUID staffId;
    private UUID requestId;

    @BeforeEach
    void setUp() {
        activeOrgId = UUID.randomUUID();
        staffId = UUID.randomUUID();
        requestId = UUID.randomUUID();
        given(organizationBean.getActiveId()).willReturn(activeOrgId);
        given(adminAuthBean.getAuthenticatedId()).willReturn(staffId);
        given(i18n.get(anyString())).willAnswer(invocation -> invocation.getArgument(0));
        given(residentDirectoryService.findMatchForRequester(any(), any(), any(), any()))
                .willReturn(Optional.empty());

        final var detail = mock(RequestDetailView.class);
        given(detail.getId()).willReturn(requestId);
        given(requestService.getDetail(requestId, activeOrgId)).willReturn(Optional.of(detail));
        given(requestService.listForOrganization(activeOrgId)).willReturn(List.of());

        facesContextMock = mockStatic(FacesContext.class);
        facesContextMock.when(FacesContext::getCurrentInstance).thenReturn(facesContext);

        bean = new RequestManagementBean();
        bean.service = requestService;
        bean.residentDirectoryService = residentDirectoryService;
        bean.documentService = documentService;
        bean.organizationBean = organizationBean;
        bean.adminAuthBean = adminAuthBean;
        bean.i18n = i18n;

        final var row = mock(RequestAdminView.class);
        given(row.getId()).willReturn(requestId);
        bean.loadDetail(row);
    }

    @AfterEach
    void tearDown() {
        facesContextMock.close();
    }

    @Test
    void shouldFlagRejectNoteAndKeepSidebarOpenWhenNoteIsBlank() {
        bean.setRejectNote("   ");

        bean.reject();

        final var message = ArgumentCaptor.forClass(FacesMessage.class);
        then(facesContext).should().addMessage(
                eq(RequestManagementBean.REJECT_NOTE_CLIENT_ID), message.capture());
        assertThat(message.getValue().getSeverity(), is(FacesMessage.SEVERITY_ERROR));
        then(facesContext).should().validationFailed();
        then(requestService).should(never()).rejectRequest(any(), any(), any(), any());
        assertThat(bean.getSelectedRequest(), is(notNullValue()));
    }

    @Test
    void shouldFlagRejectNoteWhenNoteIsMissing() {
        bean.setRejectNote(null);

        bean.reject();

        then(facesContext).should().validationFailed();
        then(requestService).should(never()).rejectRequest(any(), any(), any(), any());
    }

    @Test
    void shouldRejectAndCloseSidebarWhenNoteIsPresent() {
        given(requestService.rejectRequest(requestId, activeOrgId, staffId, "Blurry ID"))
                .willReturn(true);
        bean.setRejectNote("Blurry ID");

        bean.reject();

        then(requestService).should().rejectRequest(requestId, activeOrgId, staffId, "Blurry ID");
        then(facesContext).should(never()).validationFailed();
        assertThat(bean.getSelectedRequest(), is(nullValue()));
    }

    @Test
    void approve_issuesRefreshesTheListAndClosesTheSidebar() {
        given(documentService.issueForRequest(requestId, activeOrgId, staffId)).willReturn(true);

        bean.approve();

        then(documentService).should().issueForRequest(requestId, activeOrgId, staffId);
        then(requestService).should().listForOrganization(activeOrgId);
        then(facesContext).should(never()).validationFailed();
        assertThat(bean.getSelectedRequest(), is(nullValue()));
    }

    @Test
    void approve_whenNothingWasIssued_closesTheSidebarWithoutRefreshing() {
        given(documentService.issueForRequest(requestId, activeOrgId, staffId)).willReturn(false);

        bean.approve();

        then(requestService).should(never()).listForOrganization(activeOrgId);
        then(facesContext).should(never()).validationFailed();
        assertThat(bean.getSelectedRequest(), is(nullValue()));
    }

    @Test
    void approve_whenRefused_showsWhyUnderApproveAndKeepsTheSidebarOpen() {
        given(documentService.issueForRequest(requestId, activeOrgId, staffId))
                .willThrow(BusinessException.signingRefused(MessageCode.SIGNING_NOT_SET_UP, null));
        given(i18n.get(eq("signing.not.set.up"), any(Object[].class))).willReturn("Signing isn't set up");

        bean.approve();

        final var message = ArgumentCaptor.forClass(FacesMessage.class);
        then(facesContext).should().addMessage(eq(RequestManagementBean.APPROVE_CLIENT_ID), message.capture());
        assertThat(message.getValue().getSeverity(), is(FacesMessage.SEVERITY_ERROR));
        assertThat(message.getValue().getSummary(), is("Signing isn't set up"));
        then(facesContext).should().validationFailed();
        then(requestService).should(never()).listForOrganization(activeOrgId);
        assertThat(bean.getSelectedRequest(), is(notNullValue()));
    }

    @Test
    void approve_withNoSelectedRequest_doesNothing() {
        bean.closeDetail();

        bean.approve();

        then(documentService).should(never()).issueForRequest(any(), any(), any());
    }
}
