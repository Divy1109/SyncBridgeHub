package dev.syncbridge.mockerp.domain;

/** ERP-01. */
public record Customer(String id, String externalRef, String name, Address shippingAddress, long version) {
}
