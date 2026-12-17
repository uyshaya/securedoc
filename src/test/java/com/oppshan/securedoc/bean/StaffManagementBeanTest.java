package com.oppshan.securedoc.bean;

import com.oppshan.securedoc.common.I18n;
import com.oppshan.securedoc.dto.StaffView;
import com.oppshan.securedoc.exception.BusinessException;
import com.oppshan.securedoc.model.Staff;
import com.oppshan.securedoc.service.StaffManagementService;
import jakarta.faces.application.FacesMessage;
import jakarta.faces.context.ExternalContext;
import jakarta.faces.context.FacesContext;
import jakarta.faces.context.Flash;
import org.jboss.logging.Logger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.MockedStatic;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.notNullValue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.mockito.BDDMockito.willAnswer;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class StaffManagementBeanTest {

    @Mock
    private StaffManagementService staffService;

    @Mock
    private OrganizationBean organizationBean;

    @Mock
    private AdminAuthBean adminAuthBean;

    @Mock
    private I18n i18n;

    @Mock
    private Logger logger;

    @Mock
    private FacesContext facesContext;

    @Mock
    private ExternalContext externalContext;

    @Mock
    private Flash flash;

    private StaffManagementBean bean;
    private MockedStatic<FacesContext> facesContextMock;
    private List<FacesMessage> capturedMessages;
    private UUID activeOrgId;

    @BeforeEach
    void setUp() {
        activeOrgId = UUID.randomUUID();
        given(organizationBean.getActiveId()).willReturn(activeOrgId);
        given(i18n.get(anyString())).willAnswer(invocation -> invocation.getArgument(0));
        given(i18n.get(anyString(), any(Object.class)))
                .willAnswer(invocation -> invocation.getArgument(0));
        given(i18n.get(anyString(), any(Object[].class)))
                .willAnswer(invocation -> invocation.getArgument(0));

        bean = new StaffManagementBean(staffService, organizationBean, adminAuthBean, i18n, logger);

        capturedMessages = new ArrayList<>();
        willAnswer(invocation -> {
            capturedMessages.add(invocation.getArgument(1));
            return null;
        }).given(facesContext).addMessage(any(), any(FacesMessage.class));

        given(facesContext.getExternalContext()).willReturn(externalContext);
        given(externalContext.getFlash()).willReturn(flash);

        facesContextMock = mockStatic(FacesContext.class);
        facesContextMock.when(FacesContext::getCurrentInstance).thenReturn(facesContext);
    }

    @AfterEach
    void tearDown() {
        facesContextMock.close();
    }

    @Test
    void shouldListStaffForActiveOrganization() {
        final var listed = List.of(
                new StaffView().setId(UUID.randomUUID()).setFirstName("Alice")
                        .setLastName("A").setRole(Staff.Role.STAFF).setActive(true),
                new StaffView().setId(UUID.randomUUID()).setFirstName("Bob")
                        .setLastName("B").setRole(Staff.Role.ADMIN).setActive(true));
        given(staffService.listByOrganization(activeOrgId)).willReturn(listed);

        // PostConstruct doesn't fire on hand-instantiation; invoke init() via reflection
        // so the reload() branch runs and populates staffList.
        invokePostConstruct(bean);

        assertThat(bean.getStaffList(), is(notNullValue()));
        assertThat(bean.getStaffList().size(), is(2));
        then(staffService).should().listByOrganization(activeOrgId);
    }

    @Test
    void shouldToggleStaffActiveStatus() {
        final var staff = new StaffView()
                .setId(UUID.randomUUID())
                .setFirstName("Alice")
                .setLastName("A")
                .setFullName("Alice A")
                .setActive(true);

        bean.toggleActive(staff);

        then(staffService).should().setActive(staff.getId(), false);
        assertThat(staff.isActive(), is(false));
    }

    @Test
    void shouldChangeStaffRoleAndUpdateRowAfterConfirmation() {
        final var staff = new StaffView()
                .setId(UUID.randomUUID())
                .setFirstName("Alice")
                .setLastName("A")
                .setFullName("Alice A")
                .setRole(Staff.Role.STAFF);

        pickRole(staff, Staff.Role.ADMIN);
        bean.confirmRoleChange();

        then(staffService).should().changeRole(staff.getId(), Staff.Role.ADMIN);
        assertThat(staff.getRole(), is(Staff.Role.ADMIN));
    }

    @Test
    void shouldSeedRoleSelectionsFromStoredRolesOnLoad() {
        final var staffId = UUID.randomUUID();
        given(staffService.listByOrganization(activeOrgId)).willReturn(List.of(
                new StaffView().setId(staffId).setFullName("Bob B").setRole(Staff.Role.ADMIN)));

        invokePostConstruct(bean);

        assertThat(bean.getRoleSelections().get(staffId), is("ADMIN"));
    }

    @Test
    void shouldSaveRoleOnlyAfterConfirmation() {
        final var staff = new StaffView()
                .setId(UUID.randomUUID())
                .setFullName("Alice A")
                .setRole(Staff.Role.STAFF);

        pickRole(staff, Staff.Role.ADMIN);

        then(staffService).should(never()).changeRole(any(), any());
        assertThat(bean.getPendingRoleChangeMessage(), is("staff.role.confirm.message.admin"));

        bean.confirmRoleChange();

        then(staffService).should().changeRole(staff.getId(), Staff.Role.ADMIN);
        assertThat(bean.getPendingRoleChangeMessage(), is(""));
    }

    @Test
    void shouldDescribeLostAccessWhenDemotingToStaff() {
        final var staff = new StaffView()
                .setId(UUID.randomUUID())
                .setFullName("Alice A")
                .setRole(Staff.Role.ADMIN);

        pickRole(staff, Staff.Role.STAFF);

        assertThat(bean.getPendingRoleChangeMessage(), is("staff.role.confirm.message.staff"));
    }

    @Test
    void shouldReloadWithoutSavingWhenRoleChangeCancelled() {
        final var staff = new StaffView()
                .setId(UUID.randomUUID())
                .setFullName("Alice A")
                .setRole(Staff.Role.STAFF);
        given(staffService.listByOrganization(activeOrgId)).willReturn(List.of());

        pickRole(staff, Staff.Role.ADMIN);
        bean.cancelRoleChange();
        bean.confirmRoleChange();

        then(staffService).should(never()).changeRole(any(), any());
        then(staffService).should().listByOrganization(activeOrgId);
    }

    @Test
    void shouldDeleteStaff() {
        final var staff = new StaffView()
                .setId(UUID.randomUUID())
                .setFirstName("Alice")
                .setLastName("A")
                .setFullName("Alice A");
        // After delete, reload() is called -- stub the lookup to return an empty list.
        given(staffService.listByOrganization(activeOrgId)).willReturn(List.of());

        bean.deleteStaff(staff);

        then(staffService).should().deleteStaff(staff.getId());
    }

    @Test
    void shouldSurfaceBusinessExceptionMessageWhenDeleteFails() {
        final var staff = new StaffView()
                .setId(UUID.randomUUID())
                .setFirstName("Alice")
                .setLastName("A")
                .setFullName("Alice A");
        willThrow(BusinessException.staffDeleteFailed(
                new RuntimeException("fk"), "Alice A"))
                .given(staffService).deleteStaff(staff.getId());

        bean.deleteStaff(staff);

        assertThat(capturedMessages.getFirst().getSummary(),
                containsString("staff.delete.failed"));
    }

    @Test
    void shouldKeepStaffActiveAndShowErrorWhenDeactivationRefused() {
        final var staff = new StaffView()
                .setId(UUID.randomUUID())
                .setFullName("Alice A")
                .setRole(Staff.Role.ADMIN)
                .setActive(true);
        willThrow(BusinessException.lastActiveAdmin("Alice A"))
                .given(staffService).setActive(staff.getId(), false);

        bean.toggleActive(staff);

        assertThat(staff.isActive(), is(true));
        assertThat(capturedMessages.getFirst().getSeverity(), is(FacesMessage.SEVERITY_ERROR));
        assertThat(capturedMessages.getFirst().getSummary(), containsString("staff.last.active.admin"));
    }

    @Test
    void shouldReloadAndShowErrorWhenRoleChangeRefused() {
        final var staff = new StaffView()
                .setId(UUID.randomUUID())
                .setFullName("Alice A")
                .setRole(Staff.Role.ADMIN);
        willThrow(BusinessException.lastActiveAdmin("Alice A"))
                .given(staffService).changeRole(staff.getId(), Staff.Role.STAFF);
        given(staffService.listByOrganization(activeOrgId)).willReturn(List.of());

        pickRole(staff, Staff.Role.STAFF);
        bean.confirmRoleChange();

        then(staffService).should().listByOrganization(activeOrgId);
        assertThat(staff.getRole(), is(Staff.Role.ADMIN));
        assertThat(capturedMessages.getFirst().getSeverity(), is(FacesMessage.SEVERITY_ERROR));
        assertThat(capturedMessages.getFirst().getSummary(), containsString("staff.last.active.admin"));
    }

    @Test
    void shouldFlagOnlyActiveAdminAsLastActiveAdmin() {
        final var admin = new StaffView().setId(UUID.randomUUID()).setFullName("Ada A")
                .setRole(Staff.Role.ADMIN).setActive(true);
        final var inactiveAdmin = new StaffView().setId(UUID.randomUUID()).setFullName("Ian I")
                .setRole(Staff.Role.ADMIN).setActive(false);
        final var staff = new StaffView().setId(UUID.randomUUID()).setFullName("Sam S")
                .setRole(Staff.Role.STAFF).setActive(true);
        given(staffService.listByOrganization(activeOrgId)).willReturn(List.of(admin, inactiveAdmin, staff));
        invokePostConstruct(bean);

        assertThat(bean.isLastActiveAdmin(admin), is(true));
        assertThat(bean.isLastActiveAdmin(inactiveAdmin), is(false));
        assertThat(bean.isLastActiveAdmin(staff), is(false));
    }

    @Test
    void shouldNotFlagAdminWhenAnotherActiveAdminExists() {
        final var first = new StaffView().setId(UUID.randomUUID()).setFullName("Ada A")
                .setRole(Staff.Role.ADMIN).setActive(true);
        final var second = new StaffView().setId(UUID.randomUUID()).setFullName("Bea B")
                .setRole(Staff.Role.ADMIN).setActive(true);
        given(staffService.listByOrganization(activeOrgId)).willReturn(List.of(first, second));
        invokePostConstruct(bean);

        assertThat(bean.isLastActiveAdmin(first), is(false));
        assertThat(bean.isLastActiveAdmin(second), is(false));
    }

    @Test
    void shouldNotFlagAdminWhenOwnerIsAlsoActive() {
        final var owner = new StaffView().setId(UUID.randomUUID()).setFullName("Olive O")
                .setRole(Staff.Role.OWNER).setActive(true);
        final var admin = new StaffView().setId(UUID.randomUUID()).setFullName("Ada A")
                .setRole(Staff.Role.ADMIN).setActive(true);
        given(staffService.listByOrganization(activeOrgId)).willReturn(List.of(owner, admin));
        invokePostConstruct(bean);

        assertThat(bean.isLastActiveAdmin(admin), is(false));
    }

    @Test
    void shouldFlagOwnerAsLastActiveAdminWhenAlone() {
        final var owner = new StaffView().setId(UUID.randomUUID()).setFullName("Olive O")
                .setRole(Staff.Role.OWNER).setActive(true);
        final var staff = new StaffView().setId(UUID.randomUUID()).setFullName("Sam S")
                .setRole(Staff.Role.STAFF).setActive(true);
        given(staffService.listByOrganization(activeOrgId)).willReturn(List.of(owner, staff));
        invokePostConstruct(bean);

        assertThat(bean.isLastActiveAdmin(owner), is(true));
    }

    @Test
    void shouldRecognizeOwnerRowOnly() {
        assertThat(bean.isOwner(new StaffView().setRole(Staff.Role.OWNER)), is(true));
        assertThat(bean.isOwner(new StaffView().setRole(Staff.Role.ADMIN)), is(false));
        assertThat(bean.isOwner(new StaffView().setRole(Staff.Role.STAFF)), is(false));
    }

    @Test
    void shouldOfferOwnershipOnlyToActiveAdminsWhenOwnerIsSignedIn() {
        given(adminAuthBean.isOwner()).willReturn(true);

        assertThat(bean.canBecomeOwner(new StaffView().setRole(Staff.Role.ADMIN).setActive(true)), is(true));
        assertThat(bean.canBecomeOwner(new StaffView().setRole(Staff.Role.ADMIN).setActive(false)), is(false));
        assertThat(bean.canBecomeOwner(new StaffView().setRole(Staff.Role.STAFF).setActive(true)), is(false));
        assertThat(bean.canBecomeOwner(new StaffView().setRole(Staff.Role.OWNER).setActive(true)), is(false));
    }

    @Test
    void shouldNotOfferOwnershipWhenSignedInUserIsNotOwner() {
        given(adminAuthBean.isOwner()).willReturn(false);

        assertThat(bean.canBecomeOwner(new StaffView().setRole(Staff.Role.ADMIN).setActive(true)), is(false));
    }

    @Test
    void shouldTransferOwnershipRefreshSessionRoleAndReload() {
        final var callerId = UUID.randomUUID();
        final var admin = new StaffView().setId(UUID.randomUUID()).setFullName("Ada A")
                .setRole(Staff.Role.ADMIN).setActive(true);
        given(adminAuthBean.getAuthenticatedId()).willReturn(callerId);
        given(staffService.listByOrganization(activeOrgId)).willReturn(List.of());

        bean.transferOwnership(admin);

        then(staffService).should().transferOwnership(activeOrgId, callerId, admin.getId());
        then(adminAuthBean).should().refreshFromDb();
        then(staffService).should().listByOrganization(activeOrgId);
        assertThat(capturedMessages.getFirst().getSeverity(), is(FacesMessage.SEVERITY_INFO));
        assertThat(capturedMessages.getFirst().getSummary(), is("staff.ownership.transferred"));
    }

    @Test
    void shouldShowErrorAndKeepSessionRoleWhenTransferRefused() {
        final var callerId = UUID.randomUUID();
        final var staffMember = new StaffView().setId(UUID.randomUUID()).setFullName("Sam S")
                .setRole(Staff.Role.STAFF).setActive(true);
        given(adminAuthBean.getAuthenticatedId()).willReturn(callerId);
        willThrow(BusinessException.ownershipTransferInvalidTarget())
                .given(staffService).transferOwnership(activeOrgId, callerId, staffMember.getId());

        bean.transferOwnership(staffMember);

        then(adminAuthBean).should(never()).refreshFromDb();
        then(staffService).should(never()).listByOrganization(any());
        assertThat(capturedMessages.getFirst().getSeverity(), is(FacesMessage.SEVERITY_ERROR));
        assertThat(capturedMessages.getFirst().getSummary(),
                containsString("staff.ownership.transfer.invalid.target"));
    }

    @Test
    void shouldShowErrorAndReloadWhenOwnerRoleChangeRefused() {
        final var owner = new StaffView()
                .setId(UUID.randomUUID())
                .setFullName("Olive O")
                .setRole(Staff.Role.OWNER);
        willThrow(BusinessException.ownerProtected("Olive O"))
                .given(staffService).changeRole(owner.getId(), Staff.Role.STAFF);
        given(staffService.listByOrganization(activeOrgId)).willReturn(List.of());

        pickRole(owner, Staff.Role.STAFF);
        bean.confirmRoleChange();

        assertThat(owner.getRole(), is(Staff.Role.OWNER));
        assertThat(capturedMessages.getFirst().getSummary(), containsString("staff.owner.protected"));
    }

    /**
     * Mirrors what the page does: JSF writes the dropdown value into
     * {@code roleSelections}, then the change listener runs.
     */
    private void pickRole(StaffView staff, Staff.Role role) {
        bean.getRoleSelections().put(staff.getId(), role.name());
        bean.requestRoleChange(staff);
    }

    /**
     * Invokes the package-private {@code init()} that {@code @PostConstruct}
     * would call inside a CDI container. Hand-instantiation skips CDI
     * lifecycle, so we drive it explicitly to exercise the reload path.
     */
    private void invokePostConstruct(StaffManagementBean target) {
        try {
            final var initMethod = StaffManagementBean.class.getDeclaredMethod("init");
            initMethod.setAccessible(true);
            initMethod.invoke(target);
        } catch (ReflectiveOperationException exception) {
            throw new RuntimeException(exception);
        }
    }
}
