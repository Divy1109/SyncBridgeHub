package dev.syncbridge.mockerp.service;

import dev.syncbridge.mockerp.domain.ErpProblem;
import dev.syncbridge.mockerp.domain.Address;
import dev.syncbridge.mockerp.domain.Customer;
import dev.syncbridge.mockerp.persistence.CustomerRepository;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** ERPAPI-01–03, ERPADM-05 and the customer part of ERPADM-08 (docs/12 §3.2). */
@Service
public class CustomerService {

    public record EnsureCustomer(String name, Address shippingAddress) {
    }

    /** Request of ERPAPI-03 as hashed for idempotency (a record keeps the field order stable). */
    public record AddressUpdate(Address address, long ifMatch) {
    }

    private final CustomerRepository customers;
    private final IdempotencyService idempotency;
    private final ErpEvents events;

    public CustomerService(CustomerRepository customers, IdempotencyService idempotency, ErpEvents events) {
        this.customers = customers;
        this.idempotency = idempotency;
        this.events = events;
    }

    /**
     * ERPAPI-03: optimistic update with {@code If-Match}; a stale version answers {@code 412 version-mismatch} with the
     * current resource. Emits {@code CustomerAddressChanged}.
     */
    public IdempotencyService.Response updateAddress(UUID key, String id, long expectedVersion, Address address) {
        return idempotency.execute(key, "PUT /customers/" + id + "/shipping-address",
                new AddressUpdate(address, expectedVersion), () -> {
                    Customer current = customers.lockById(id)
                            .orElseThrow(() -> new ErpProblem(404, "not-found", "Customer " + id + " does not exist"));
                    if (current.version() != expectedVersion) {
                        throw new ErpProblem(412, "version-mismatch", "Customer " + id + " is at version "
                                + current.version() + ", not " + expectedVersion, java.util.Map.of("current", current));
                    }
                    Customer updated = customers.updateAddress(id, address);
                    events.customerAddressChanged(updated);
                    return new IdempotencyService.Response(200, updated);
                });
    }

    /** ERPADM-05: an ERP user edits the address (emits {@code CustomerAddressChanged}, no hub command). */
    @Transactional
    public Customer adminEditAddress(String id, Address address) {
        customers.lockById(id).orElseThrow(() -> new ErpProblem(404, "not-found", "Customer " + id + " does not exist"));
        Customer updated = customers.updateAddress(id, address);
        events.customerAddressChanged(updated);
        return updated;
    }

    /** ERPADM-08: a silent edit, as if made outside any integration: version moves, no event. */
    @Transactional
    public Customer silentEditAddress(String id, Address address) {
        customers.lockById(id).orElseThrow(() -> new ErpProblem(404, "not-found", "Customer " + id + " does not exist"));
        return customers.updateAddress(id, address);
    }

    /** Creates the customer for a Salesforce Account once; an existing one is returned unchanged ({@code 200}). */
    public IdempotencyService.Response ensure(UUID key, String sfAccountId, EnsureCustomer request) {
        return idempotency.execute(key, "PUT /customers/by-external-ref/" + sfAccountId, request, () -> {
            var existing = customers.findByExternalRef(sfAccountId);
            if (existing.isPresent()) {
                return new IdempotencyService.Response(200, existing.get());
            }
            return customers.insert(sfAccountId, request.name(), request.shippingAddress())
                    .map(c -> new IdempotencyService.Response(201, c))
                    .orElseGet(() -> new IdempotencyService.Response(200,
                            customers.findByExternalRef(sfAccountId).orElseThrow()));
        });
    }

    @Transactional(readOnly = true)
    public Customer get(String id) {
        return customers.findById(id)
                .orElseThrow(() -> new ErpProblem(404, "not-found", "Customer " + id + " does not exist"));
    }
}
