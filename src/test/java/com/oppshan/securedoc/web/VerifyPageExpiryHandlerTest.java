package com.oppshan.securedoc.web;

import jakarta.faces.FacesException;
import jakarta.faces.application.ViewExpiredException;
import jakarta.faces.context.ExceptionHandler;
import jakarta.faces.context.ExternalContext;
import jakarta.faces.context.FacesContext;
import jakarta.faces.event.ExceptionQueuedEvent;
import jakarta.faces.event.ExceptionQueuedEventContext;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.List;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.empty;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class VerifyPageExpiryHandlerTest {

    @Mock
    private ExceptionHandler wrapped;

    @Mock
    private FacesContext facesContext;

    @Mock
    private ExternalContext externalContext;

    private final List<ExceptionQueuedEvent> unhandled = new ArrayList<>();

    private VerifyPageExpiryHandler handler;

    @BeforeEach
    void setUp() {
        handler = new VerifyPageExpiryHandler(wrapped);
        given(wrapped.getUnhandledExceptionQueuedEvents()).willReturn(unhandled);
        given(facesContext.getExternalContext()).willReturn(externalContext);
        given(externalContext.getRequestContextPath()).willReturn("/app");
    }

    @Test
    void handle_redirectsAnExpiredVerifyViewToAFreshPage() throws IOException {
        queue(new ViewExpiredException("/verify.xhtml"));

        handler.handle();

        then(externalContext).should().redirect("/app/verify.xhtml?expired=true");
        then(facesContext).should().responseComplete();
        assertThat(unhandled, empty());
        then(wrapped).should().handle();
    }

    @Test
    void handle_findsTheExpiredViewInsideAWrappingException() throws IOException {
        queue(new FacesException(new ViewExpiredException("/verify.xhtml")));

        handler.handle();

        then(externalContext).should().redirect("/app/verify.xhtml?expired=true");
    }

    @Test
    void handle_leavesAnExpiredViewOfAnotherPageAlone() throws IOException {
        final var otherPage = queue(new ViewExpiredException("/request/portal.xhtml"));

        handler.handle();

        then(externalContext).should(never()).redirect(anyString());
        assertThat(unhandled, contains(otherPage));
        then(wrapped).should().handle();
    }

    @Test
    void handle_leavesOtherExceptionsAlone() throws IOException {
        final var failure = queue(new IllegalStateException("boom"));

        handler.handle();

        then(externalContext).should(never()).redirect(anyString());
        assertThat(unhandled, contains(failure));
    }

    @Test
    void handle_withNothingQueued_justDelegates() throws IOException {
        handler.handle();

        then(externalContext).should(never()).redirect(anyString());
        then(wrapped).should().handle();
    }

    @Test
    void handle_whenTheRedirectFails_reportsIt() throws IOException {
        queue(new ViewExpiredException("/verify.xhtml"));
        willThrow(new IOException("connection reset")).given(externalContext).redirect(anyString());

        assertThrows(UncheckedIOException.class, handler::handle);
    }

    private ExceptionQueuedEvent queue(Throwable exception) {
        final var eventContext = mock(ExceptionQueuedEventContext.class);
        given(eventContext.getException()).willReturn(exception);
        given(eventContext.getContext()).willReturn(facesContext);
        final var event = mock(ExceptionQueuedEvent.class);
        given(event.getContext()).willReturn(eventContext);
        unhandled.add(event);
        return event;
    }
}
