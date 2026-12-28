package dev.syncbridge.fixtures;

import com.github.tomakehurst.wiremock.common.Json;
import com.github.tomakehurst.wiremock.extension.Parameters;
import com.github.tomakehurst.wiremock.extension.ResponseDefinitionTransformerV2;
import com.github.tomakehurst.wiremock.http.ResponseDefinition;
import com.github.tomakehurst.wiremock.stubbing.ServeEvent;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * WireMock transformer {@code composite-echo} for the Salesforce Composite Collections PATCH: one result per record of
 * the request, in order, {@code success: true} unless the stub's parameter {@code fail} maps the record ID to a
 * Salesforce {@code statusCode} (for example {@code FIELD_CUSTOM_VALIDATION_EXCEPTION} or {@code UNABLE_TO_LOCK_ROW}).
 * Only stubs that name it use it.
 */
public final class CompositeEcho implements ResponseDefinitionTransformerV2 {

    public static final String NAME = "composite-echo";

    @Override
    public String getName() {
        return NAME;
    }

    @Override
    public boolean applyGlobally() {
        return false;
    }

    @Override
    @SuppressWarnings("unchecked")
    public ResponseDefinition transform(ServeEvent event) {
        Map<String, Object> request = Json.read(event.getRequest().getBodyAsString(), Map.class);
        Parameters p = event.getTransformerParameters();
        Map<String, Object> fail = p != null && p.containsKey("fail") ? (Map<String, Object>) p.get("fail") : Map.of();
        List<Map<String, Object>> results = new ArrayList<>();
        for (Object o : (List<Object>) request.getOrDefault("records", List.of())) {
            String id = String.valueOf(((Map<String, Object>) o).get("id"));
            Object code = fail.get(id);
            if (code == null) {
                results.add(Map.of("id", id, "success", true, "errors", List.of()));
            } else {
                results.add(Map.of("success", false, "errors", List.of(Map.of("statusCode", code,
                        "message", "Injected " + code, "fields", List.of()))));
            }
        }
        Integer delay = event.getResponseDefinition().getFixedDelayMilliseconds();
        return com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder.responseDefinition().withStatus(200)
                .withHeader("Content-Type", "application/json").withBody(Json.write(results))
                .withFixedDelay(delay).build(); // keeps a stub's fixed delay (FC-01 crash window)
    }
}
