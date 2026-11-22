package com.oppshan.securedoc.dto;

import org.junit.jupiter.api.Test;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;

class RequestDetailViewTest {

    @Test
    void shouldReadHouseNumberStraightIntoStreet() {
        final var detail = addressOf("12", null, "Mabini St.", "Purok 4");

        assertThat(detail.getStreetAddress(), is("12 Mabini St., Purok 4"));
    }

    @Test
    void shouldCommaSeparateUnitAndBuildingFromStreet() {
        final var detail = addressOf("Unit 3B", "Mango Tower", "Mabini St.", null);

        assertThat(detail.getStreetAddress(), is("Unit 3B, Mango Tower, Mabini St."));
    }

    @Test
    void shouldUsePurokAloneForRuralAddress() {
        final var detail = addressOf(null, null, null, "Sitio Kalubihan");

        assertThat(detail.getStreetAddress(), is("Sitio Kalubihan"));
    }

    @Test
    void shouldSkipBlankPartsAndTrimTheRest() {
        final var detail = addressOf("  ", " ", " Mabini St. ", "");

        assertThat(detail.getStreetAddress(), is("Mabini St."));
    }

    @Test
    void shouldBeEmptyForRequestsWithoutAnAddress() {
        final var detail = addressOf(null, null, null, null);

        assertThat(detail.getStreetAddress(), is(""));
    }

    private static RequestDetailView addressOf(String houseNumber, String building, String street, String purok) {
        final var detail = new RequestDetailView();
        detail.setHouseNumber(houseNumber);
        detail.setBuilding(building);
        detail.setStreet(street);
        detail.setPurok(purok);
        return detail;
    }
}
