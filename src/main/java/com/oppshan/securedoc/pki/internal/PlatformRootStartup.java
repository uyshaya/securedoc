package com.oppshan.securedoc.pki.internal;

import io.quarkus.runtime.StartupEvent;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;

import java.time.Instant;
import java.time.temporal.ChronoUnit;

/**
 * Makes sure the SecureDoc root exists, and that its key opens, before the
 * server takes requests. A separate bean so the call goes through
 * {@link PlatformRoot}'s transaction interceptor.
 */
@ApplicationScoped
class PlatformRootStartup {

    void createRootIfMissing(@Observes StartupEvent startupEvent, PlatformRoot platformRoot) {
        platformRoot.createIfMissing(Instant.now().truncatedTo(ChronoUnit.SECONDS));
    }
}
