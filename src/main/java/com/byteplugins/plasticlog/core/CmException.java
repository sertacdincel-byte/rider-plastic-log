package com.byteplugins.plasticlog.core;

/** A cm command failed; the message is what cm said. */
public final class CmException extends Exception {
    private static final long serialVersionUID = 1;

    public CmException(String message) {
        super(message);
    }

    public CmException(String message, Throwable cause) {
        super(message, cause);
    }
}
