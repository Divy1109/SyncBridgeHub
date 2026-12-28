package dev.syncbridge.erp.application;

/** The message cannot be understood as a command (bad JSON, missing field, unknown type or version): {@code POISON}. */
public class PoisonCommandException extends RuntimeException {

    public PoisonCommandException(String message) {
        super(message);
    }

    public PoisonCommandException(String message, Throwable cause) {
        super(message, cause);
    }
}
