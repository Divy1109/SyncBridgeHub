package dev.syncbridge.sync.domain;

/** Canonical customer keyed by the Salesforce Account ID (BR-04, ERP-01 {@code external_ref}). */
public record CanonicalCustomer(String sfAccountId, String name, CanonicalAddress shippingAddress) {
}
