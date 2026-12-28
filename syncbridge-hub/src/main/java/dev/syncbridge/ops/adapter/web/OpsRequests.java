package dev.syncbridge.ops.adapter.web;

import dev.syncbridge.ops.application.Caller;
import dev.syncbridge.ops.application.Masking;
import dev.syncbridge.ops.application.OpsMutations;
import dev.syncbridge.ops.domain.OpsRole;
import dev.syncbridge.platform.api.ApiProblemException;
import java.util.List;
import java.util.Map;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.exc.MismatchedInputException;
import tools.jackson.databind.exc.UnrecognizedPropertyException;
import tools.jackson.databind.json.JsonMapper;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;

/** Shared request handling of the ops controllers: the caller, actor header rules and JSON responses. */
final class OpsRequests {

    private OpsRequests() {
    }

    /** The caller of a read; actor headers are optional. */
    static Caller reader(@Nullable String actorId, @Nullable String actorName) {
        Jwt jwt = (Jwt) SecurityContextHolder.getContext().getAuthentication().getPrincipal();
        OpsRole role = OpsRole.ofSubject(jwt.getSubject()).orElseThrow();
        return new Caller(role, jwt.getSubject(), actorId, actorName, jwt.getClaimAsString("iss"));
    }

    /** The caller of a mutation: docs/11 §2.2 needs a Salesforce user ID (18 characters) and a username. */
    static Caller mutator(String actorId, String actorName) {
        if (actorId.length() != 18 || !actorId.chars().allMatch(Character::isLetterOrDigit) || actorName.isBlank()
                || actorName.length() > 255) {
            throw new ApiProblemException(400, "validation-failed", "Actor headers are not valid",
                    Map.of("errors", List.of(Map.of("field", "X-SB-Actor-Id", "message",
                            "an 18-character Salesforce user ID and a username are required"))));
        }
        return reader(actorId, actorName);
    }

    /** A read response as the caller may see it: masked for viewers, with {@code X-SB-Masked: true} (docs/11 §2.6). */
    static ResponseEntity<Object> read(Caller caller, Object body) {
        ResponseEntity.BodyBuilder b = ResponseEntity.ok();
        if (Masking.applies(caller)) {
            b.header("X-SB-Masked", "true");
        }
        return b.body(java.util.Objects.requireNonNull(Masking.forCaller(caller, body)));
    }

    /** {@code {"items": [...]}} for an unpaged list. */
    static Map<String, Object> items(List<?> items) {
        return Map.of("items", items);
    }

    private static final JsonMapper STRICT = JsonMapper.builder()
            .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES).build();
    private static final Validator VALIDATOR = Validation.buildDefaultValidatorFactory().getValidator();

    /**
     * A mutation body: unknown fields are refused (docs/14 §8 API3) and bean validation applied; both are
     * {@code 400 validation-failed} with {@code errors[]}; text that is not JSON is {@code 400 malformed-json}.
     */
    static <T> T body(@Nullable String json, Class<T> type) {
        if (json == null || json.isBlank()) {
            throw new ApiProblemException(400, "malformed-json", "A JSON body is required");
        }
        T value;
        try {
            value = STRICT.readValue(json, type);
        } catch (UnrecognizedPropertyException e) {
            throw invalid(e.getPropertyName(), "unknown field");
        } catch (MismatchedInputException e) {
            String field = e.getPath().isEmpty() ? "body" : String.valueOf(e.getPath().getLast().getPropertyName());
            throw invalid(field, "has the wrong type");
        } catch (JacksonException e) {
            throw new ApiProblemException(400, "malformed-json", "Body is not valid JSON");
        }
        Set<ConstraintViolation<T>> violations = VALIDATOR.validate(value);
        if (!violations.isEmpty()) {
            List<Map<String, String>> errors = violations.stream()
                    .map(v -> Map.of("field", v.getPropertyPath().toString(), "message", v.getMessage()))
                    .sorted(java.util.Comparator.comparing(m -> m.get("field"))).toList();
            throw new ApiProblemException(400, "validation-failed", "Request has invalid fields",
                    Map.of("errors", errors));
        }
        return value;
    }

    /** A dry run's optional body as a plain map (no reason or key needed, docs/11 §2.10). */
    @SuppressWarnings("unchecked")
    static Map<String, Object> dryRunBody(@Nullable String json) {
        if (json == null || json.isBlank()) {
            return Map.of();
        }
        try {
            return STRICT.readValue(json, Map.class);
        } catch (JacksonException e) {
            throw new ApiProblemException(400, "malformed-json", "Body is not valid JSON");
        }
    }

    private static ApiProblemException invalid(String field, String message) {
        return new ApiProblemException(400, "validation-failed", "Request has invalid fields",
                Map.of("errors", List.of(Map.of("field", field, "message", message))));
    }

    /** The key of a mutation; missing → {@code 400 idempotency-key-missing}, not a UUID → validation. */
    static java.util.UUID key(@Nullable String key) {
        if (key == null || key.isBlank()) {
            throw new ApiProblemException(400, "idempotency-key-missing", "Idempotency-Key header is required");
        }
        try {
            return java.util.UUID.fromString(key);
        } catch (IllegalArgumentException e) {
            throw invalid("Idempotency-Key", "must be a UUID");
        }
    }

    /** The caller of a mutation, with actor headers required ({@code 400 actor-missing}). */
    static Caller mutatorOrMissing(@Nullable String actorId, @Nullable String actorName) {
        if (actorId == null || actorName == null) {
            throw new ApiProblemException(400, "actor-missing", "X-SB-Actor-Id and X-SB-Actor-Name are required");
        }
        return mutator(actorId, actorName);
    }

    static ResponseEntity<String> json(OpsMutations.Response r) {
        return ResponseEntity.status(r.status())
                .contentType(r.status() >= 400 ? MediaType.APPLICATION_PROBLEM_JSON : MediaType.APPLICATION_JSON)
                .body(r.json());
    }
}
