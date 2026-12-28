package com.oppshan.securedoc.web;

import jakarta.faces.context.ExceptionHandler;
import jakarta.faces.context.ExceptionHandlerFactory;

/**
 * Installs {@link VerifyPageExpiryHandler} in front of the default
 * exception handler; registered in {@code faces-config.xml}.
 */
public class VerifyPageExpiryHandlerFactory extends ExceptionHandlerFactory {

    public VerifyPageExpiryHandlerFactory(ExceptionHandlerFactory wrapped) {
        super(wrapped);
    }

    @Override
    public ExceptionHandler getExceptionHandler() {
        return new VerifyPageExpiryHandler(getWrapped().getExceptionHandler());
    }
}
