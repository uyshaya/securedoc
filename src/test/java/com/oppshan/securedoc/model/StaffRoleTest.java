package com.oppshan.securedoc.model;

import org.junit.jupiter.api.Test;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;

class StaffRoleTest {

    @Test
    void shouldGrantAdminAccessToAdminAndOwnerOnly() {
        assertThat(Staff.Role.ADMIN.hasAdminAccess(), is(true));
        assertThat(Staff.Role.OWNER.hasAdminAccess(), is(true));
        assertThat(Staff.Role.STAFF.hasAdminAccess(), is(false));
    }

    @Test
    void shouldPointEachRoleAtItsMessageKey() {
        assertThat(Staff.Role.ADMIN.getMessageKey(), is("staff.role.admin"));
        assertThat(Staff.Role.STAFF.getMessageKey(), is("staff.role.staff"));
        assertThat(Staff.Role.OWNER.getMessageKey(), is("staff.role.owner"));
    }
}
