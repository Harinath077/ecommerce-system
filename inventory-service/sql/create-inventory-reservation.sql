-- Run once in the existing Inventory Service database before deploying this version.
-- Stop inventory writes and complete or reconcile outstanding reservations first.
BEGIN;

LOCK TABLE inventory IN SHARE ROW EXCLUSIVE MODE;

DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM inventory WHERE reserved_quantity IS DISTINCT FROM 0) THEN
        RAISE EXCEPTION 'Resolve outstanding inventory reservations before migrating';
    END IF;
END $$;

CREATE TABLE inventory_reservation (
    idempotency_key varchar(255) PRIMARY KEY,
    product_id bigint NOT NULL,
    quantity integer NOT NULL,
    status varchar(8) NOT NULL,
    CONSTRAINT ck_inventory_reservation_quantity CHECK (quantity > 0),
    CONSTRAINT ck_inventory_reservation_status CHECK (status IN ('RESERVED', 'RELEASED'))
);

COMMIT;
