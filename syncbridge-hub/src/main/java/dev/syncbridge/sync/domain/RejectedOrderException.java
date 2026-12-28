package dev.syncbridge.sync.domain;

/**
 * Thrown by the order transformer when the snapshot breaks a business rule (BR-02/BR-03). Still a
 * {@link ValidationException}; the inbox processor applies its {@link #rejection()} instead of quarantining the event.
 */
public class RejectedOrderException extends ValidationException {

    private final RejectedOrder rejection;

    public RejectedOrderException(RejectedOrder rejection) {
        super(rejection.violations());
        this.rejection = rejection;
    }

    public RejectedOrder rejection() {
        return rejection;
    }
}
