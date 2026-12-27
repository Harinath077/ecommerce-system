-- Read-only. Run in inventory_db before upgrading an existing installation.
-- Review every row returned against the stock and reservation history.
-- Two records could represent a retry or separate receipts. Never assume a sum.
SELECT product_id, id, available_quantity, reserved_quantity
FROM inventory
WHERE product_id IS NULL OR product_id IN (
    SELECT product_id
    FROM inventory
    GROUP BY product_id
    HAVING COUNT(*) > 1
)
ORDER BY product_id, id;
