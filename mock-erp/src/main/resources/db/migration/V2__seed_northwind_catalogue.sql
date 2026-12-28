-- V2 · Synthetic Northwind catalogue (docs/17 §3). SKU-SEAL-005 has stock 6 for the out-of-stock path (UC-02).
INSERT INTO erp.product (id, sku, name) VALUES
    ('P-000101', 'SKU-PUMP-100', 'Centrifugal pump 100'),
    ('P-000102', 'SKU-VALVE-020', 'Gate valve 20 mm'),
    ('P-000103', 'SKU-SEAL-005', 'Mechanical seal 5');
INSERT INTO erp.price (product_id, currency, list_price_minor) VALUES
    ('P-000101', 'INR', 1250000),
    ('P-000102', 'INR', 180000),
    ('P-000103', 'INR', 25000);
INSERT INTO erp.stock_item (product_id, on_hand) VALUES
    ('P-000101', 50),
    ('P-000102', 200),
    ('P-000103', 6);
