# Preventing concurrent stock inconsistencies

## Problem

Previously, `reserveInventory()` and `releaseInventory()` loaded an entity,
changed its quantities in Java and saved it. With simultaneous requests,
two transactions could read the same quantities and overwrite one another.

For example, with one unit available, both buyers could read 1, both succeed,
and the database would still show only one recorded reservation.

## Solution

The repository now uses two JPQL bulk updates. PostgreSQL checks the
condition as part of the write.

```sql
UPDATE inventory
SET available_quantity = available_quantity - :quantity,
    reserved_quantity = reserved_quantity + :quantity
WHERE product_id = :productId
  AND available_quantity >= :quantity;
```

The release query performs the reverse operation and requires enough reserved
stock. Both update timestamps as well.

Why this works under PostgreSQL's default READ COMMITTED isolation:

- An UPDATE acquires a lock on the target row.
- A concurrent UPDATE of that row waits for the first transaction.
- PostgreSQL rechecks the WHERE condition against the committed row.
- The repository returns the number of updated rows (1 or 0).

In the service, `@Transactional` keeps the update and subsequent lookup in
the same database transaction. The write lock remains held until commit. The
lookup distinguishes a missing product (404) from insufficient quantities (400)
and provides the resulting stock snapshot.

`@Modifying` tells Spring Data that the JPQL statement changes rows and
returns the affected row count. Bulk updates bypass the managed entity's
lifecycle hooks, so the query sets `updatedAt` explicitly. Automatic flushing
and clearing prevent a later lookup from returning stale managed state.

The existing positive-quantity request validation remains in the controller.

## Database requirement

Each product must have exactly one inventory row. Apply the earlier
unique-product-ID fix, including its schema migration for an existing database.
See [sql/README.md](../sql/README.md). A fresh database is created from the
updated entity mapping by the existing Hibernate configuration.

## Try it locally

Use a disposable PostgreSQL database for these tests. Set the existing
`DB_URL`, `DB_USERNAME`, and `DB_PASSWORD` environment variables to the test
database. With Java 21 and Maven, from the repository root:

```bash
mvn -f inventory-service/pom.xml test
```

The integration tests hold a row lock until two concurrent requests attempt
their updates. This reproduces the old race deterministically. They require
PostgreSQL and use separate connections against the dedicated test database.

Manual API example, using a previously unused product ID:

1. POST /inventory with `{"productId":101,"quantity":1}`. Expect 201.
2. Send two requests concurrently to POST /inventory/reserve with
   `{"productId":101,"quantity":1,"idempotencyKey":"request-a"}` and
   `{"productId":101,"quantity":1,"idempotencyKey":"request-b"}`.
3. Expect one 200 and one 400 (the existing insufficient-stock response).
4. GET /inventory/101 should report 0 available and 1 reserved.
5. Attempt to release 2 units. Expect 400 with stock unchanged.
6. Release 1 unit. GET /inventory/101 should now report 1 available and
   0 reserved.

## Scope

This fixes simultaneous stock updates and prevents releasing more than the
aggregate reserved quantity. It does not track which order owns a reservation
or deduplicate repeated reserve/release requests. Add per-order reservation
records and idempotency before relying on automatic distributed retries.
Order and Payment orchestration is unchanged.
