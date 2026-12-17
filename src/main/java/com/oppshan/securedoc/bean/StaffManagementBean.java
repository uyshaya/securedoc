package com.oppshan.securedoc.bean;

import com.oppshan.securedoc.common.I18n;
import com.oppshan.securedoc.dto.StaffView;
import com.oppshan.securedoc.exception.BusinessException;
import com.oppshan.securedoc.model.Staff;
import com.oppshan.securedoc.service.StaffManagementService;
import jakarta.annotation.PostConstruct;
import jakarta.faces.application.FacesMessage;
import jakarta.faces.context.FacesContext;
import jakarta.faces.model.SelectItem;
import jakarta.faces.view.ViewScoped;
import jakarta.inject.Inject;
import jakarta.inject.Named;
import org.jboss.logging.Logger;

import java.io.Serial;
import java.io.Serializable;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Backs /admin/staff/staff-management.xhtml. Admin-only -- enforced by
 * {@code AdminAuthFilter} for the /admin/staff/* path prefix. Handles
 * activation/deactivation (i.e. approving pending registrations or
 * disabling existing accounts), role changes, ownership transfer and
 * deletion. Self-service registration is the only way new staff rows are
 * created.
 */
@Named
@ViewScoped
public class StaffManagementBean implements Serializable {

    @Serial
    private static final long serialVersionUID = 7771533201193136439L;

    private final StaffManagementService staffManagementService;
    private final OrganizationBean organizationBean;
    private final AdminAuthBean adminAuthBean;
    private final I18n i18n;
    private final Logger logger;

    private List<StaffView> staffList;

    // Role dropdown values, keyed by staff id and holding Staff.Role names.
    // The dropdowns bind here rather than to StaffView.role: StaffView's
    // setters return this for chaining, so EL treats its properties as
    // read-only and the dropdown's model update would fail.
    private final Map<UUID, String> roleSelections = new HashMap<>();

    private StaffView pendingRoleChange;
    private Staff.Role pendingRole;

    @Inject
    public StaffManagementBean(StaffManagementService staffManagementService,
                               OrganizationBean organizationBean,
                               AdminAuthBean adminAuthBean,
                               I18n i18n,
                               Logger logger) {
        this.staffManagementService = staffManagementService;
        this.organizationBean = organizationBean;
        this.adminAuthBean = adminAuthBean;
        this.i18n = i18n;
        this.logger = logger;
    }

    protected StaffManagementBean() {
        this(null, null, null, null, null);
    }

    public void toggleActive(StaffView staff) {
        logger.tracef("Toggling active flag for staff %s (currently %s)", staff.getId(), staff.isActive());
        final var nextActiveState = !staff.isActive();
        try {
            staffManagementService.setActive(staff.getId(), nextActiveState);
        } catch (BusinessException businessException) {
            logger.debugf("Toggling staff %s failed with business error %s",
                    staff.getId(), businessException.getMessageCode());
            addBusinessError(businessException);
            return;
        }
        staff.setActive(nextActiveState);

        final var messageKey = nextActiveState ? "staff.activated" : "staff.deactivated";
        FacesContext.getCurrentInstance().addMessage(null,
                info(i18n.get(messageKey, staff.getFullName())));
    }

    /**
     * First step of a role change: remembers the row whose dropdown was
     * changed, and the role picked in {@link #roleSelections}, so the
     * confirmation dialog can describe it. Nothing is saved until
     * {@link #confirmRoleChange()}.
     */
    public void requestRoleChange(StaffView staff) {
        final var selected = roleSelections.get(staff.getId());
        logger.tracef("Requesting confirmation to change staff %s role to %s", staff.getId(), selected);
        if (selected == null) {
            return;
        }

        pendingRoleChange = staff;
        pendingRole = Staff.Role.valueOf(selected);
    }

    public void confirmRoleChange() {
        if (pendingRoleChange == null || pendingRole == null) {
            return;
        }

        final var staff = pendingRoleChange;
        final var role = pendingRole;
        pendingRoleChange = null;
        pendingRole = null;
        applyRoleChange(staff, role);
    }

    /**
     * Drops the pending change and reloads the list so the dropdown goes
     * back to the stored role.
     */
    public void cancelRoleChange() {
        logger.tracef("Cancelled role change for staff %s",
                pendingRoleChange == null ? null : pendingRoleChange.getId());
        pendingRoleChange = null;
        pendingRole = null;
        reload();
    }

    public String getPendingRoleChangeMessage() {
        if (pendingRoleChange == null || pendingRole == null) {
            return "";
        }

        final var messageKey = pendingRole == Staff.Role.ADMIN
                ? "staff.role.confirm.message.admin"
                : "staff.role.confirm.message.staff";
        return i18n.get(messageKey, pendingRoleChange.getFullName());
    }

    public Map<UUID, String> getRoleSelections() {
        return roleSelections;
    }

    public List<SelectItem> getRoleOptions() {
        return List.of(
                new SelectItem(Staff.Role.STAFF.name(), i18n.get("staff.role.staff")),
                new SelectItem(Staff.Role.ADMIN.name(), i18n.get("staff.role.admin"))
        );
    }

    /**
     * Hands ownership to {@code staff}: they become OWNER and the signed-in
     * owner becomes ADMIN. The page asks for confirmation first.
     */
    public void transferOwnership(StaffView staff) {
        logger.tracef("Transferring ownership to staff %s", staff.getId());
        try {
            staffManagementService.transferOwnership(organizationBean.getActiveId(),
                    adminAuthBean.getAuthenticatedId(), staff.getId());
        } catch (BusinessException businessException) {
            logger.debugf("Transferring ownership to staff %s failed with business error %s",
                    staff.getId(), businessException.getMessageCode());
            addBusinessError(businessException);
            return;
        }

        adminAuthBean.refreshFromDb();
        reload();
        FacesContext.getCurrentInstance().addMessage(null,
                info(i18n.get("staff.ownership.transferred", staff.getFullName())));
    }

    public void deleteStaff(StaffView staff) {
        logger.tracef("Deleting staff %s", staff.getId());
        try {
            staffManagementService.deleteStaff(staff.getId());
            FacesContext.getCurrentInstance().addMessage(null,
                    info(i18n.get("staff.deleted", staff.getFullName())));
            reload();
        } catch (BusinessException businessException) {
            logger.debugf("Deleting staff %s failed with business error %s",
                    staff.getId(), businessException.getMessageCode());
            addBusinessError(businessException);
        } catch (RuntimeException deleteFailure) {
            logger.warnf(deleteFailure, "Unexpected error while deleting staff %s", staff.getId());
            FacesContext.getCurrentInstance().addMessage(null,
                    error(i18n.get("staff.delete.failed", staff.getFullName())));
        }
    }

    public List<StaffView> getStaffList() {
        return staffList;
    }

    /**
     * True when {@code staff} is the organization's only active member with
     * admin access (ADMIN or OWNER), so the page disables their Deactivate
     * button. The service enforces the same rule
     * ({@code StaffManagementService#setActive}); this only keeps the button
     * from looking available.
     */
    public boolean isLastActiveAdmin(StaffView staff) {
        if (!staff.isActive() || !staff.getRole().hasAdminAccess()) {
            return false;
        }

        final var activeAdmins = staffList.stream()
                .filter(member -> member.isActive() && member.getRole().hasAdminAccess())
                .count();
        return activeAdmins <= 1;
    }

    /**
     * True for the owner's row, which shows an "Owner" label in place of the
     * role dropdown and has no Deactivate or Delete button.
     */
    public boolean isOwner(StaffView staff) {
        return staff.getRole() == Staff.Role.OWNER;
    }

    /**
     * True when the signed-in owner may hand ownership to {@code staff}:
     * only active admins can become the owner.
     */
    public boolean canBecomeOwner(StaffView staff) {
        return adminAuthBean.isOwner()
                && staff.isActive()
                && staff.getRole() == Staff.Role.ADMIN;
    }

    @PostConstruct
    void init() {
        reload();
    }

    /**
     * Persists {@code role} for {@code staff}. A refused change reloads the
     * list so the dropdown goes back to the stored role.
     */
    private void applyRoleChange(StaffView staff, Staff.Role role) {
        logger.tracef("Changing staff %s role to %s", staff.getId(), role);
        try {
            staffManagementService.changeRole(staff.getId(), role);
        } catch (BusinessException businessException) {
            logger.debugf("Changing staff %s role failed with business error %s",
                    staff.getId(), businessException.getMessageCode());
            addBusinessError(businessException);
            reload();
            return;
        }

        staff.setRole(role);
        FacesContext.getCurrentInstance().addMessage(null,
                info(i18n.get("staff.role.changed", staff.getFullName(), roleLabel(role))));
    }

    private String roleLabel(Staff.Role role) {
        return i18n.get(role.getMessageKey());
    }

    private void addBusinessError(BusinessException businessException) {
        FacesContext.getCurrentInstance().addMessage(null,
                error(i18n.get(businessException.getMessageCode().getValue(),
                        businessException.getArguments())));
    }

    private static FacesMessage error(String summary) {
        return new FacesMessage(FacesMessage.SEVERITY_ERROR, summary, null);
    }

    private static FacesMessage info(String summary) {
        return new FacesMessage(FacesMessage.SEVERITY_INFO, summary, null);
    }

    private void reload() {
        final var activeOrganizationId = organizationBean.getActiveId();
        staffList = staffManagementService.listByOrganization(activeOrganizationId);
        roleSelections.clear();
        for (final var staff : staffList) {
            roleSelections.put(staff.getId(), staff.getRole().name());
        }
    }
}
