package dev.syncbridge.platform.api;

/** This process's identity for leases and claims: {@code <hostname>:<pid>:<start-uuid-prefix>} (docs/10 §6). */
public record InstanceId(String value) {

    @Override
    public String toString() {
        return value;
    }
}
