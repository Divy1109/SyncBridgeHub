package dev.syncbridge.mockerp.api;

import dev.syncbridge.mockerp.chaos.FaultRuleService;
import dev.syncbridge.mockerp.domain.FaultRule;
import dev.syncbridge.mockerp.domain.FaultType;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** ERPADM-01..03. */
@RestController
@RequestMapping("/erp/admin/faults")
class AdminFaultController {

    record NewFaultRule(@NotBlank String endpointPattern, @Nullable String httpMethod, @NotNull FaultType faultType,
                        @Nullable @DecimalMin("0") @DecimalMax("1") Double probability,
                        @Nullable @Min(0) @Max(120_000) Integer delayMs, @Nullable @Min(0) Integer remainingCount,
                        @Nullable @Min(1) Long ttlSeconds, @Nullable Long seed) {
    }

    private final FaultRuleService faults;

    AdminFaultController(FaultRuleService faults) {
        this.faults = faults;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    FaultRule add(@Valid @RequestBody NewFaultRule r) {
        return faults.add(r.endpointPattern(), r.httpMethod() == null ? "*" : r.httpMethod(), r.faultType(),
                r.probability() == null ? 1.0 : r.probability(), r.delayMs() == null ? 0 : r.delayMs(),
                r.remainingCount(), r.ttlSeconds(), r.seed());
    }

    @GetMapping
    List<FaultRule> all() {
        return faults.all();
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void remove(@org.springframework.web.bind.annotation.PathVariable java.util.UUID id) {
        faults.remove(id);
    }

    @DeleteMapping
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void clear() {
        faults.clear();
    }
}
