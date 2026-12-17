package com.oppshan.securedoc.service;

import com.oppshan.securedoc.exception.BusinessException;
import com.oppshan.securedoc.exception.MessageCode;
import com.oppshan.securedoc.model.Organization;
import com.oppshan.securedoc.model.Staff;
import com.oppshan.securedoc.repository.StaffRepository;
import org.jboss.logging.Logger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.util.Optional;
import java.util.UUID;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.mockito.Mockito.never;

/**
 * Unit tests for every rule in {@link StaffManagementService}, with the
 * repository mocked. {@code StaffManagementServiceTest} covers the same
 * service against the real database (queries, transactions).
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class StaffManagementServiceRulesTest {

    private static final UUID ORGANIZATION_ID = UUID.randomUUID();
    private static final UUID OTHER_ORGANIZATION_ID = UUID.randomUUID();

    @Mock
    private StaffRepository staffRepository;

    private StaffManagementService staffManagementService;

    @BeforeEach
    void setUp() {
        staffManagementService = new StaffManagementService(staffRepository,
                Logger.getLogger(StaffManagementServiceRulesTest.class));
    }

    @Nested
    class SetActive {

        @Test
        void activatesWithoutCheckingAdminCount() {
            final var pendingStaff = storedStaff(Staff.Role.STAFF, false, ORGANIZATION_ID);

            staffManagementService.setActive(pendingStaff.getId(), true);

            then(staffRepository).should().setActive(pendingStaff.getId(), true);
            then(staffRepository).should(never()).countActiveAdminsByOrganizationId(any());
        }

        @Test
        void deactivatesStaffWithoutCheckingAdminCount() {
            final var staffMember = storedStaff(Staff.Role.STAFF, true, ORGANIZATION_ID);

            staffManagementService.setActive(staffMember.getId(), false);

            then(staffRepository).should().setActive(staffMember.getId(), false);
            then(staffRepository).should(never()).countActiveAdminsByOrganizationId(any());
        }

        @Test
        void refusesDeactivatingOwner() {
            final var owner = storedStaff(Staff.Role.OWNER, true, ORGANIZATION_ID);
            given(staffRepository.countActiveAdminsByOrganizationId(ORGANIZATION_ID)).willReturn(3L);

            final var refused = assertThrows(BusinessException.class,
                    () -> staffManagementService.setActive(owner.getId(), false));

            assertThat(refused.getMessageCode(), is(MessageCode.STAFF_OWNER_PROTECTED));
            then(staffRepository).should(never()).setActive(any(), anyBoolean());
        }

        @Test
        void refusesDeactivatingLastActiveAdmin() {
            final var admin = storedStaff(Staff.Role.ADMIN, true, ORGANIZATION_ID);
            given(staffRepository.countActiveAdminsByOrganizationId(ORGANIZATION_ID)).willReturn(1L);

            final var refused = assertThrows(BusinessException.class,
                    () -> staffManagementService.setActive(admin.getId(), false));

            assertThat(refused.getMessageCode(), is(MessageCode.STAFF_LAST_ACTIVE_ADMIN));
            then(staffRepository).should(never()).setActive(any(), anyBoolean());
        }

        @Test
        void deactivatesAdminWhenOwnerAlsoHasAdminAccess() {
            final var admin = storedStaff(Staff.Role.ADMIN, true, ORGANIZATION_ID);
            given(staffRepository.countActiveAdminsByOrganizationId(ORGANIZATION_ID)).willReturn(2L);

            staffManagementService.setActive(admin.getId(), false);

            then(staffRepository).should().setActive(admin.getId(), false);
        }

        @Test
        void deactivatesAlreadyInactiveAdminWithoutCheckingAdminCount() {
            final var inactiveAdmin = storedStaff(Staff.Role.ADMIN, false, ORGANIZATION_ID);

            staffManagementService.setActive(inactiveAdmin.getId(), false);

            then(staffRepository).should().setActive(inactiveAdmin.getId(), false);
            then(staffRepository).should(never()).countActiveAdminsByOrganizationId(any());
        }

        @Test
        void passesUnknownStaffThroughToRepository() {
            final var unknownStaffId = UUID.randomUUID();
            given(staffRepository.findById(unknownStaffId)).willReturn(Optional.empty());

            staffManagementService.setActive(unknownStaffId, false);

            then(staffRepository).should().setActive(unknownStaffId, false);
        }
    }

    @Nested
    class ChangeRole {

        @Test
        void refusesAssigningOwnerWithoutLookingUpStaff() {
            final var admin = storedStaff(Staff.Role.ADMIN, true, ORGANIZATION_ID);

            final var refused = assertThrows(BusinessException.class,
                    () -> staffManagementService.changeRole(admin.getId(), Staff.Role.OWNER));

            assertThat(refused.getMessageCode(), is(MessageCode.STAFF_OWNER_ROLE_NOT_ASSIGNABLE));
            then(staffRepository).should(never()).findById(any());
            then(staffRepository).should(never()).setRole(any(), any());
        }

        @Test
        void refusesDemotingOwnerToAdmin() {
            final var owner = storedStaff(Staff.Role.OWNER, true, ORGANIZATION_ID);

            final var refused = assertThrows(BusinessException.class,
                    () -> staffManagementService.changeRole(owner.getId(), Staff.Role.ADMIN));

            assertThat(refused.getMessageCode(), is(MessageCode.STAFF_OWNER_PROTECTED));
            then(staffRepository).should(never()).setRole(any(), any());
        }

        @Test
        void refusesDemotingOwnerToStaff() {
            final var owner = storedStaff(Staff.Role.OWNER, true, ORGANIZATION_ID);
            given(staffRepository.countActiveAdminsByOrganizationId(ORGANIZATION_ID)).willReturn(3L);

            final var refused = assertThrows(BusinessException.class,
                    () -> staffManagementService.changeRole(owner.getId(), Staff.Role.STAFF));

            assertThat(refused.getMessageCode(), is(MessageCode.STAFF_OWNER_PROTECTED));
            then(staffRepository).should(never()).setRole(any(), any());
        }

        @Test
        void refusesDemotingLastActiveAdmin() {
            final var admin = storedStaff(Staff.Role.ADMIN, true, ORGANIZATION_ID);
            given(staffRepository.countActiveAdminsByOrganizationId(ORGANIZATION_ID)).willReturn(1L);

            final var refused = assertThrows(BusinessException.class,
                    () -> staffManagementService.changeRole(admin.getId(), Staff.Role.STAFF));

            assertThat(refused.getMessageCode(), is(MessageCode.STAFF_LAST_ACTIVE_ADMIN));
            then(staffRepository).should(never()).setRole(any(), any());
        }

        @Test
        void demotesAdminWhenAnotherActiveAdminExists() {
            final var admin = storedStaff(Staff.Role.ADMIN, true, ORGANIZATION_ID);
            given(staffRepository.countActiveAdminsByOrganizationId(ORGANIZATION_ID)).willReturn(2L);

            staffManagementService.changeRole(admin.getId(), Staff.Role.STAFF);

            then(staffRepository).should().setRole(admin.getId(), Staff.Role.STAFF);
        }

        @Test
        void promotesStaffToAdminWithoutCheckingAdminCount() {
            final var staffMember = storedStaff(Staff.Role.STAFF, true, ORGANIZATION_ID);

            staffManagementService.changeRole(staffMember.getId(), Staff.Role.ADMIN);

            then(staffRepository).should().setRole(staffMember.getId(), Staff.Role.ADMIN);
            then(staffRepository).should(never()).countActiveAdminsByOrganizationId(any());
        }

        @Test
        void keepsAdminAsAdminWithoutCheckingAdminCount() {
            final var admin = storedStaff(Staff.Role.ADMIN, true, ORGANIZATION_ID);

            staffManagementService.changeRole(admin.getId(), Staff.Role.ADMIN);

            then(staffRepository).should().setRole(admin.getId(), Staff.Role.ADMIN);
            then(staffRepository).should(never()).countActiveAdminsByOrganizationId(any());
        }
    }

    @Nested
    class DeleteStaff {

        @Test
        void refusesDeletingOwner() {
            final var owner = storedStaff(Staff.Role.OWNER, true, ORGANIZATION_ID);
            given(staffRepository.countActiveAdminsByOrganizationId(ORGANIZATION_ID)).willReturn(3L);

            final var refused = assertThrows(BusinessException.class,
                    () -> staffManagementService.deleteStaff(owner.getId()));

            assertThat(refused.getMessageCode(), is(MessageCode.STAFF_OWNER_PROTECTED));
            then(staffRepository).should(never()).deleteById(any());
        }

        @Test
        void refusesDeletingLastActiveAdmin() {
            final var admin = storedStaff(Staff.Role.ADMIN, true, ORGANIZATION_ID);
            given(staffRepository.countActiveAdminsByOrganizationId(ORGANIZATION_ID)).willReturn(1L);

            final var refused = assertThrows(BusinessException.class,
                    () -> staffManagementService.deleteStaff(admin.getId()));

            assertThat(refused.getMessageCode(), is(MessageCode.STAFF_LAST_ACTIVE_ADMIN));
            then(staffRepository).should(never()).deleteById(any());
        }

        @Test
        void deletesStaffMember() {
            final var staffMember = storedStaff(Staff.Role.STAFF, true, ORGANIZATION_ID);

            staffManagementService.deleteStaff(staffMember.getId());

            then(staffRepository).should().deleteById(staffMember.getId());
        }
    }

    @Nested
    class TransferOwnership {

        @Test
        void swapsOwnerAndAdminRoles() {
            final var owner = storedStaff(Staff.Role.OWNER, true, ORGANIZATION_ID);
            final var admin = storedStaff(Staff.Role.ADMIN, true, ORGANIZATION_ID);

            staffManagementService.transferOwnership(ORGANIZATION_ID, owner.getId(), admin.getId());

            final InOrder writeOrder = Mockito.inOrder(staffRepository);
            writeOrder.verify(staffRepository).setRole(owner.getId(), Staff.Role.ADMIN);
            writeOrder.verify(staffRepository).setRole(admin.getId(), Staff.Role.OWNER);
        }

        @Test
        void refusesUnknownCaller() {
            final var unknownCallerId = UUID.randomUUID();
            given(staffRepository.findById(unknownCallerId)).willReturn(Optional.empty());
            final var admin = storedStaff(Staff.Role.ADMIN, true, ORGANIZATION_ID);

            assertTransferRefused(unknownCallerId, admin.getId(), MessageCode.STAFF_OWNERSHIP_TRANSFER_NOT_OWNER);
        }

        @Test
        void refusesCallerWhoIsOnlyAdmin() {
            final var caller = storedStaff(Staff.Role.ADMIN, true, ORGANIZATION_ID);
            final var admin = storedStaff(Staff.Role.ADMIN, true, ORGANIZATION_ID);

            assertTransferRefused(caller.getId(), admin.getId(), MessageCode.STAFF_OWNERSHIP_TRANSFER_NOT_OWNER);
        }

        @Test
        void refusesOwnerOfAnotherOrganization() {
            final var foreignOwner = storedStaff(Staff.Role.OWNER, true, OTHER_ORGANIZATION_ID);
            final var admin = storedStaff(Staff.Role.ADMIN, true, ORGANIZATION_ID);

            assertTransferRefused(foreignOwner.getId(), admin.getId(),
                    MessageCode.STAFF_OWNERSHIP_TRANSFER_NOT_OWNER);
        }

        @Test
        void refusesInactiveOwner() {
            final var inactiveOwner = storedStaff(Staff.Role.OWNER, false, ORGANIZATION_ID);
            final var admin = storedStaff(Staff.Role.ADMIN, true, ORGANIZATION_ID);

            assertTransferRefused(inactiveOwner.getId(), admin.getId(),
                    MessageCode.STAFF_OWNERSHIP_TRANSFER_NOT_OWNER);
        }

        @Test
        void refusesUnknownTarget() {
            final var owner = storedStaff(Staff.Role.OWNER, true, ORGANIZATION_ID);
            final var unknownTargetId = UUID.randomUUID();
            given(staffRepository.findById(unknownTargetId)).willReturn(Optional.empty());

            assertTransferRefused(owner.getId(), unknownTargetId,
                    MessageCode.STAFF_OWNERSHIP_TRANSFER_INVALID_TARGET);
        }

        @Test
        void refusesTargetWhoIsOnlyStaff() {
            final var owner = storedStaff(Staff.Role.OWNER, true, ORGANIZATION_ID);
            final var staffMember = storedStaff(Staff.Role.STAFF, true, ORGANIZATION_ID);

            assertTransferRefused(owner.getId(), staffMember.getId(),
                    MessageCode.STAFF_OWNERSHIP_TRANSFER_INVALID_TARGET);
        }

        @Test
        void refusesInactiveAdminTarget() {
            final var owner = storedStaff(Staff.Role.OWNER, true, ORGANIZATION_ID);
            final var inactiveAdmin = storedStaff(Staff.Role.ADMIN, false, ORGANIZATION_ID);

            assertTransferRefused(owner.getId(), inactiveAdmin.getId(),
                    MessageCode.STAFF_OWNERSHIP_TRANSFER_INVALID_TARGET);
        }

        @Test
        void refusesAdminOfAnotherOrganization() {
            final var owner = storedStaff(Staff.Role.OWNER, true, ORGANIZATION_ID);
            final var foreignAdmin = storedStaff(Staff.Role.ADMIN, true, OTHER_ORGANIZATION_ID);

            assertTransferRefused(owner.getId(), foreignAdmin.getId(),
                    MessageCode.STAFF_OWNERSHIP_TRANSFER_INVALID_TARGET);
        }

        @Test
        void refusesTransferToSelf() {
            final var owner = storedStaff(Staff.Role.OWNER, true, ORGANIZATION_ID);

            assertTransferRefused(owner.getId(), owner.getId(),
                    MessageCode.STAFF_OWNERSHIP_TRANSFER_INVALID_TARGET);
        }

        private void assertTransferRefused(UUID callerId, UUID newOwnerId, MessageCode expectedCode) {
            final var refused = assertThrows(BusinessException.class,
                    () -> staffManagementService.transferOwnership(ORGANIZATION_ID, callerId, newOwnerId));

            assertThat(refused.getMessageCode(), is(expectedCode));
            then(staffRepository).should(never()).setRole(any(), any());
        }
    }

    /**
     * Builds a staff row in {@code organizationId} and makes
     * {@code findById} return it.
     */
    private Staff storedStaff(Staff.Role role, boolean active, UUID organizationId) {
        final var staff = new Staff()
                .setId(UUID.randomUUID())
                .setOrganization(new Organization().setId(organizationId))
                .setFirstName("Test")
                .setLastName(role.name())
                .setRole(role)
                .setActive(active);
        given(staffRepository.findById(staff.getId())).willReturn(Optional.of(staff));
        return staff;
    }
}
