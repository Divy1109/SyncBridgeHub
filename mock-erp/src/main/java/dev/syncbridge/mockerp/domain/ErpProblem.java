package dev.syncbridge.mockerp.domain;

import java.util.Map;

/** An RFC 9457 answer of the mock ERP, {@code type = urn:mockerp:problem:<code>} (docs/12 §3.1). */
public class ErpProblem extends RuntimeException {

    private final int status;
    private final String code;
    private final Map<String, Object> properties;

    public ErpProblem(int status, String code, String detail) {
        this(status, code, detail, Map.of());
    }

    public ErpProblem(int status, String code, String detail, Map<String, Object> properties) {
        super(detail);
        this.status = status;
        this.code = code;
        this.properties = properties;
    }

    public int status() {
        return status;
    }

    public String code() {
        return code;
    }

    public Map<String, Object> properties() {
        return properties;
    }
}
