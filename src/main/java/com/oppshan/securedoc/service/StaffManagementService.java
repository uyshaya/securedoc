package com.oppshan.securedoc.service;

import com.oppshan.securedoc.dto.StaffView;
import com.oppshan.securedoc.exception.BusinessException;
import com.oppshan.securedoc.model.Staff;
import com.oppshan.securedoc.repository.StaffRepository;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;
import jakarta.validation.constraints.NotNull;
import org.jboss.logging.Logger;

import java.util.List;
import java.util.UUID;

/**
 * Admin-driven staff CRUD scoped to a single organization. Self-service
 * staff creation lives in {@link AdminAuthService#createStaff} (called
 * from {@code AdminRegistrationBean}); this service only handles
 * activation / deactivation and role / deletion changes for existing rows.
 *
 * <p>Every organization keeps at least one active admin: deactivating,
 * demoting or deleting the last one is refused with
 * {@link BusinessException#lastActiveAdmin}.
 */
@ApplicationScoped
public class StaffManagementService {

    private final StaffRepository staffRepo;
    private final Logger logger;

    @Inject
    public StaffManagementService(StaffRepository staffRepo, Logger logger) {
        this.staffRepo = staffRepo;
        this.logger = logger;
    }

    @Transactional
    public List<StaffView> listByOrganization(@NotNull UUID organizationId) {
        logger.tracef("Listing staff in organization %s", organizationId);
        return staffRepo.listByOrganizationId(organizationId).stream()
                .map(Staff::toView)
                .toList();
    }

    @Transactional
    public void setActive(@NotNull UUID staffId, boolean active) {
        logger.tracef("Setting staff %s active flag to %s", staffId, active);
        if (!active) {
            requireAnotherActiveAdmin(staffId);
        }

        staffRepo.setActive(staffId, active);
        logger.debugf("Updated staff %s active flag to %s", staffId, active);
    }

    @Transactional
    public void changeRole(@NotNull UUID staffId, @NotNull Staff.Role role) {
        logger.tracef("Changing staff %s role to %s", staffId, role);
        if (role != Staff.Role.ADMIN) {
            requireAnotherActiveAdmin(staffId);
        }

        staffRepo.setRole(staffId, role);
        logger.debugf("Updated staff %s role to %s", staffId, role);
    }

    /**
     * Hard-delete. Will fail if the staff is referenced by an existing
     * request (processed_by) -- caller should surface the error and
     * consider deactivating instead.
     */
    @Transactional
    public void deleteStaff(@NotNull UUID staffId) {
        logger.tracef("Deleting staff %s", staffId);
        requireAnotherActiveAdmin(staffId);

        staffRepo.deleteById(staffId);
        logger.debugf("Deleted staff %s", staffId);
    }

    /**
     * Throws when {@code staffId} is an active admin and no other active
     * admin exists in the same organization -- i.e. when removing their
     * admin access would leave the organization without one.
     */
    private void requireAnotherActiveAdmin(UUID staffId) {
        final var staff = staffRepo.findById(staffId).orElse(null);
        if (staff == null || staff.getRole() != Staff.Role.ADMIN || !staff.isActive()) {
            return;
        }

        final var organizationId = staff.getOrganization().getId();
        final var activeAdmins = staffRepo.countActiveByOrganizationIdAndRole(organizationId, Staff.Role.ADMIN);
        if (activeAdmins <= 1) {
            logger.debugf("Refused change to staff %s -- last active admin in organization %s",
                    staffId, organizationId);
            throw BusinessException.lastActiveAdmin(staff.getFullName());
        }
    }
}
