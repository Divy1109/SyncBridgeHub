package dev.syncbridge.mockerp.api;

import dev.syncbridge.mockerp.domain.ErpProblem;
import dev.syncbridge.mockerp.domain.Customer;
import dev.syncbridge.mockerp.service.CustomerService;
import dev.syncbridge.mockerp.service.IdempotencyService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.UUID;
import java.util.regex.Matcher;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** ERPAPI-01–03. */
@RestController
@RequestMapping("/erp/v1/customers")
class CustomerController {

    static final java.util.regex.Pattern SF_ID = java.util.regex.Pattern.compile("[a-zA-Z0-9]{15}([a-zA-Z0-9]{3})?");

    record AddressBody(@NotBlank @Size(max = 255) String street, @NotBlank @Size(max = 80) String city,
                       @Size(max = 80) String state, @Size(max = 20) String postalCode,
                       @NotBlank @Pattern(regexp = "[A-Z]{2}") String country) {
    }

    record EnsureCustomerBody(@NotBlank @Size(max = 255) String name, @NotNull @Valid AddressBody shippingAddress) {
    }

    private final CustomerService customers;

    CustomerController(CustomerService customers) {
        this.customers = customers;
    }

    @PutMapping("/by-external-ref/{sfAccountId}")
    ResponseEntity<Object> ensure(@PathVariable String sfAccountId, @RequestHeader("Idempotency-Key") UUID key,
                                  @Valid @RequestBody EnsureCustomerBody body) {
        Matcher m = SF_ID.matcher(sfAccountId);
        if (!m.matches()) {
            throw new ErpProblem(400, "validation-failed", "sfAccountId must be a 15 or 18 character Salesforce Id");
        }
        AddressBody a = body.shippingAddress();
        IdempotencyService.Response r = customers.ensure(key, sfAccountId, new CustomerService.EnsureCustomer(
                body.name(), new dev.syncbridge.mockerp.domain.Address(a.street(), a.city(), a.state(),
                a.postalCode(), a.country())));
        return ResponseEntity.status(r.status()).body(r.body());
    }

    /** ERPAPI-03: {@code If-Match: "<version>"} is required. */
    @PutMapping("/{id}/shipping-address")
    ResponseEntity<Object> updateAddress(@PathVariable String id, @RequestHeader("Idempotency-Key") UUID key,
                                         @RequestHeader("If-Match") String ifMatch, @Valid @RequestBody AddressBody a) {
        long expected;
        try {
            expected = Long.parseLong(ifMatch.replace("W/", "").replace("\"", "").strip());
        } catch (NumberFormatException e) {
            throw new ErpProblem(400, "validation-failed", "If-Match must be a quoted version number");
        }
        IdempotencyService.Response r = customers.updateAddress(key, id, expected,
                new dev.syncbridge.mockerp.domain.Address(a.street(), a.city(), a.state(), a.postalCode(), a.country()));
        return ResponseEntity.status(r.status()).body(r.body());
    }

    @GetMapping("/{id}")
    ResponseEntity<Customer> get(@PathVariable String id) {
        Customer c = customers.get(id);
        return ResponseEntity.ok().eTag("\"" + c.version() + "\"").body(c);
    }
}
