package com.oppshan.securedoc.service;

import com.oppshan.securedoc.exception.BusinessException;
import com.oppshan.securedoc.exception.MessageCode;
import com.oppshan.securedoc.model.Organization;
import com.oppshan.securedoc.pki.api.CertificateSummary;
import com.oppshan.securedoc.pki.api.PkiAdministration;
import com.oppshan.securedoc.pki.api.PkiException;
import com.oppshan.securedoc.pki.api.PkiStatus;
import com.oppshan.securedoc.repository.OrganizationRepository;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;
import jakarta.validation.constraints.NotNull;
import org.jboss.logging.Logger;

import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * The app's side of the owner's Certificates page. Calls the pki module
 * through {@link PkiAdministration} and turns its refusals into
 * {@link BusinessException}s. Access is owner-only, enforced by
 * {@code AdminAuthFilter}.
 */
@ApplicationScoped
public class CertificateManagementService {

    private final PkiAdministration pkiAdministration;
    private final OrganizationRepository organizationRepository;
    private final Logger logger;

    @Inject
    public CertificateManagementService(PkiAdministration pkiAdministration,
                                        OrganizationRepository organizationRepository,
                                        Logger logger) {
        this.pkiAdministration = pkiAdministration;
        this.organizationRepository = organizationRepository;
        this.logger = logger;
    }

    public PkiStatus getStatus(@NotNull UUID organizationId) {
        logger.tracef("Reading signing status of organization %s", organizationId);
        return pkiAdministration.status(organizationId);
    }

    /**
     * Every signing certificate the organization has had, newest first.
     */
    public List<CertificateSummary> getIntermediates(@NotNull UUID organizationId) {
        logger.tracef("Reading the signing certificates of organization %s", organizationId);
        return pkiAdministration.intermediates(organizationId);
    }

    /**
     * Gives the organization its signing certificate, signed straight away
     * by the SecureDoc root.
     */
    @Transactional
    public CertificateSummary setUpSigning(@NotNull UUID organizationId) {
        logger.tracef("Setting up signing for organization %s", organizationId);
        final var organizationName = requireOrganizationName(organizationId);
        final var intermediate = mapRefusals(organizationId,
                () -> pkiAdministration.setUp(organizationId, organizationName));
        logger.debugf("Set up signing for organization %s with certificate %s", organizationId, intermediate.id());
        return intermediate;
    }

    private String requireOrganizationName(UUID organizationId) {
        return organizationRepository.findById(organizationId)
                .map(Organization::getName)
                .orElseThrow(() -> BusinessException.unknownOrganization(organizationId));
    }

    /**
     * Runs a pki call, turning the refusals an owner can act on into
     * {@link BusinessException}s. Other failures pass through unchanged.
     */
    private <T> T mapRefusals(UUID organizationId, Supplier<T> pkiCall) {
        try {
            return pkiCall.get();
        } catch (PkiException pkiException) {
            final var messageCode = messageCodeFor(pkiException.getCode());
            if (messageCode == null) {
                throw pkiException;
            }
            logger.debugf("Signing setup for organization %s refused: %s", organizationId, pkiException.getCode());
            throw BusinessException.signingRefused(messageCode, pkiException);
        }
    }

    private static MessageCode messageCodeFor(PkiException.Code code) {
        return switch (code) {
            case ROOT_NOT_CONFIGURED -> MessageCode.SIGNING_ROOT_NOT_CONFIGURED;
            case ALREADY_SET_UP -> MessageCode.SIGNING_ALREADY_SET_UP;
            case NOT_SET_UP, INTERMEDIATE_UNUSABLE, UNKNOWN_CERTIFICATE, ALREADY_REVOKED, REASON_NOT_ALLOWED,
                 INVALID_COMPROMISE_TIME -> null;
        };
    }
}
