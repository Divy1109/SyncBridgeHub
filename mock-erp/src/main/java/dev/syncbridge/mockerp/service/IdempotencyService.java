package dev.syncbridge.mockerp.service;

import dev.syncbridge.mockerp.domain.ErpProblem;
import dev.syncbridge.mockerp.persistence.IdempotencyRepository;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/**
 * Idempotency of every mutating ERP call (docs/12 §3.1, ERP-08): the first response for a key is stored in the same
 * transaction as the work and returned for every repeat; the same key with a different request is {@code 422}. 4xx
 * business answers are stored too (their partial work rolled back to a savepoint), so a retry sees the same answer.
 */
@Service
public class IdempotencyService {

    public record Response(int status, Object body) {
    }

    private final IdempotencyRepository records;
    private final JsonMapper json;
    private final TransactionTemplate savepoint;

    public IdempotencyService(IdempotencyRepository records, JsonMapper json, PlatformTransactionManager tm) {
        this.records = records;
        this.json = json;
        this.savepoint = new TransactionTemplate(tm);
        this.savepoint.setPropagationBehavior(TransactionDefinition.PROPAGATION_NESTED);
    }

    @Transactional(noRollbackFor = ErpProblem.class)
    public Response execute(UUID key, String endpoint, Object request, Supplier<Response> work) {
        byte[] hash = sha256(endpoint + "\n" + json.writeValueAsString(request));
        records.lockKey(key);
        Optional<IdempotencyRepository.Stored> stored = records.find(key);
        if (stored.isPresent()) {
            if (!stored.get().endpoint().equals(endpoint) || !Arrays.equals(stored.get().requestHash(), hash)) {
                throw new ErpProblem(422, "idempotency-key-reused", "Idempotency-Key was used for a different request");
            }
            String body = stored.get().bodyJson();
            return new Response(stored.get().status(), body == null ? null : json.readValue(body, Object.class));
        }
        Response response;
        try {
            response = savepoint.execute(status -> work.get());
        } catch (ErpProblem p) {
            if (p.status() >= 500) {
                throw p;
            }
            Map<String, Object> body = new java.util.LinkedHashMap<>();
            body.put("type", "urn:mockerp:problem:" + p.code());
            body.put("status", p.status());
            body.put("code", p.code());
            body.put("detail", p.getMessage());
            body.putAll(p.properties());
            records.insert(key, endpoint, hash, p.status(), json.writeValueAsString(body));
            throw p;
        }
        records.insert(key, endpoint, hash, response.status(),
                response.body() == null ? null : json.writeValueAsString(response.body()));
        return response;
    }

    static byte[] sha256(String s) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
