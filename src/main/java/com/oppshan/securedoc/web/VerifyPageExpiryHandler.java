package com.oppshan.securedoc.web;

import jakarta.faces.application.ViewExpiredException;
import jakarta.faces.context.ExceptionHandler;
import jakarta.faces.context.ExceptionHandlerWrapper;
import jakarta.faces.context.FacesContext;
import jakarta.faces.event.ExceptionQueuedEvent;
import org.jboss.logging.Logger;

import java.io.IOException;
import java.io.UncheckedIOException;

/**
 * Sends a verifier whose {@code /verify.xhtml} view expired (the session
 * timed out with the page open, or the server restarted) to a fresh page
 * with {@code ?expired=true}, which explains it, instead of the raw error.
 * Works for ajax and full posts alike: {@code ExternalContext.redirect}
 * answers an ajax request with a partial-response redirect.
 *
 * <p>Every other exception, and an expired view of any other page, goes to
 * the wrapped handler unchanged; admin pages have their own expiry
 * redirect in {@link AdminAuthFilter}.
 */
public class VerifyPageExpiryHandler extends ExceptionHandlerWrapper {

    static final String VERIFY_VIEW_ID = "/verify.xhtml";
    static final String EXPIRED_QUERY = "?expired=true";

    private static final Logger LOGGER = Logger.getLogger(VerifyPageExpiryHandler.class);

    public VerifyPageExpiryHandler(ExceptionHandler wrapped) {
        super(wrapped);
    }

    @Override
    public void handle() {
        final var events = getUnhandledExceptionQueuedEvents().iterator();
        while (events.hasNext()) {
            final var event = events.next();
            if (isExpiredVerifyView(event)) {
                events.remove();
                redirectToFreshPage(event.getContext().getContext());
            }
        }
        getWrapped().handle();
    }

    private static boolean isExpiredVerifyView(ExceptionQueuedEvent event) {
        for (Throwable cause = event.getContext().getException(); cause != null; cause = cause.getCause()) {
            if (cause instanceof ViewExpiredException viewExpired) {
                return VERIFY_VIEW_ID.equals(viewExpired.getViewId());
            }
        }
        return false;
    }

    private static void redirectToFreshPage(FacesContext facesContext) {
        final var externalContext = facesContext.getExternalContext();
        LOGGER.debugf("Verify page view expired; sending the verifier to a fresh page");
        try {
            externalContext.redirect(externalContext.getRequestContextPath() + VERIFY_VIEW_ID + EXPIRED_QUERY);
        } catch (IOException redirectFailure) {
            throw new UncheckedIOException(redirectFailure);
        }
        facesContext.responseComplete();
    }
}
