package dev.syncbridge.mockerp.domain;

/** Canonical address of docs/10 §6. */
public record Address(String street, String city, String state, String postalCode, String country) {
}
