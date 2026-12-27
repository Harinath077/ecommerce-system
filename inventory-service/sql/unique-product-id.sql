-- One-time migration for an existing inventory_db, before starting the new code.
-- First run check-product-ids.sql. Resolve every reported row before continuing.
-- Pause writes during the migration. This statement never merges or deletes rows.
-- PostgreSQL rejects the entire change if null or duplicate product IDs remain.
ALTER TABLE inventory
    ALTER COLUMN product_id SET NOT NULL,
    ADD CONSTRAINT uk_inventory_product_id UNIQUE (product_id);
