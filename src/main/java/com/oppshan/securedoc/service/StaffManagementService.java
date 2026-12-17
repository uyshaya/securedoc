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
 * activation / deactivation, role changes, ownership transfer and deletion
 * for existing rows.
 *
 * <p>Rules:
 * <ul>
 *   <li>Every organization keeps at least one active member with admin
 *       access (ADMIN or OWNER): deactivating, demoting or deleting the last
 *       one is refused with {@link BusinessException#lastActiveAdmin}.</li>
 *   <li>The OWNER can't be deactivated, deleted or given another role
 *       ({@link BusinessException#ownerProtected}); ownership only moves
 *       through {@link #transferOwnership}.</li>
 *   <li>{@link #changeRole} never assigns OWNER
 *       ({@link BusinessException#ownerRoleNotAssignable}).</li>
 * </ul>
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
            requireRemovable(staffId);
        }

        staffRepo.setActive(staffId, active);
        logger.debugf("Updated staff %s active flag to %s", staffId, active);
    }

    @Transactional
    public void changeRole(@NotNull UUID staffId, @NotNull Staff.Role role) {
        logger.tracef("Changing staff %s role to %s", staffId, role);
        requireAssignable(role);
        requireRoleChangeAllowed(staffId, role);

        staffRepo.setRole(staffId, role);
        logger.debugf("Updated staff %s role to %s", staffId, role);
    }

    /**
     * Hands the OWNER role from {@code callerId} to {@code newOwnerId} in one
     * transaction: the caller becomes ADMIN and the new owner OWNER. The
     * caller must be the organization's active OWNER, and the new owner an
     * active ADMIN of the same organization.
     */
    @Transactional
    public void transferOwnership(@NotNull UUID organizationId,
                                  @NotNull UUID callerId,
                                  @NotNull UUID newOwnerId) {
        logger.tracef("Transferring ownership of organization %s from staff %s to staff %s",
                organizationId, callerId, newOwnerId);
        final var currentOwner = requireActiveOwner(organizationId, callerId);
        final var newOwner = requireTransferTarget(organizationId, newOwnerId);

        staffRepo.setRole(currentOwner.getId(), Staff.Role.ADMIN);
        staffRepo.setRole(newOwner.getId(), Staff.Role.OWNER);
        logger.debugf("Transferred ownership of organization %s from staff %s to staff %s",
                organizationId, currentOwner.getId(), newOwner.getId());
    }

    /**
     * Hard-delete. Will fail if the staff is referenced by an existing
     * request (processed_by) -- caller should surface the error and
     * consider deactivating instead.
     */
    @Transactional
    public void deleteStaff(@NotNull UUID staffId) {
        logger.tracef("Deleting staff %s", staffId);
        requireRemovable(staffId);

        staffRepo.deleteById(staffId);
        logger.debugf("Deleted staff %s", staffId);
    }

    /**
     * Guards deactivation and deletion: the owner is never removable, and
     * the last active member with admin access isn't either.
     */
    private void requireRemovable(UUID staffId) {
        staffRepo.findById(staffId).ifPresent(staff -> {
            requireNotOwner(staff);
            requireAnotherActiveAdmin(staff);
        });
    }

    private void requireRoleChangeAllowed(UUID staffId, Staff.Role role) {
        staffRepo.findById(staffId).ifPresent(staff -> {
            requireNotOwner(staff);
            if (!role.hasAdminAccess()) {
                requireAnotherActiveAdmin(staff);
            }
        });
    }

    private void requireAssignable(Staff.Role role) {
        if (role == Staff.Role.OWNER) {
            logger.debugf("Refused role change to OWNER -- ownership only moves by transfer");
            throw BusinessException.ownerRoleNotAssignable();
        }
    }

    private void requireNotOwner(Staff staff) {
        if (staff.getRole() == Staff.Role.OWNER) {
            logger.debugf("Refused change to staff %s -- they are the organization's owner", staff.getId());
            throw BusinessException.ownerProtected(staff.getFullName());
        }
    }

    /**
     * Throws when {@code staff} is an active member with admin access and no
     * other one exists in the same organization -- i.e. when removing their
     * admin access would leave the organization without any.
     */
    private void requireAnotherActiveAdmin(Staff staff) {
        if (!staff.isActive() || !staff.getRole().hasAdminAccess()) {
            return;
        }

        final var organizationId = staff.getOrganization().getId();
        final var activeAdmins = staffRepo.countActiveAdminsByOrganizationId(organizationId);
        if (activeAdmins <= 1) {
            logger.debugf("Refused change to staff %s -- last active admin in organization %s",
                    staff.getId(), organizationId);
            throw BusinessException.lastActiveAdmin(staff.getFullName());
        }
    }

    private Staff requireActiveOwner(UUID organizationId, UUID callerId) {
        return staffRepo.findById(callerId)
                .filter(caller -> belongsTo(caller, organizationId))
                .filter(caller -> caller.isActive() && caller.getRole() == Staff.Role.OWNER)
                .orElseThrow(() -> {
                    logger.debugf("Refused ownership transfer -- staff %s is not the active owner of organization %s",
                            callerId, organizationId);
                    return BusinessException.ownershipTransferNotOwner();
                });
    }

    private Staff requireTransferTarget(UUID organizationId, UUID newOwnerId) {
        return staffRepo.findById(newOwnerId)
                .filter(candidate -> belongsTo(candidate, organizationId))
                .filter(candidate -> candidate.isActive() && candidate.getRole() == Staff.Role.ADMIN)
                .orElseThrow(() -> {
                    logger.debugf("Refused ownership transfer -- staff %s is not an active admin of organization %s",
                            newOwnerId, organizationId);
                    return BusinessException.ownershipTransferInvalidTarget();
                });
    }

    private static boolean belongsTo(Staff staff, UUID organizationId) {
        return staff.getOrganization() != null && organizationId.equals(staff.getOrganization().getId());
    }
}
