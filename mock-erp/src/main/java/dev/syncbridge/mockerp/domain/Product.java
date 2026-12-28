package dev.syncbridge.mockerp.domain;

/** ERP-02 product master row. */
public record Product(String id, String sku, String name, boolean active, long version) {
}
