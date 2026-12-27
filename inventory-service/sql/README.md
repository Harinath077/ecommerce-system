# One inventory record per product

`POST /inventory` creates an inventory record. The first request returns 201.
Another create for the same product returns 409 and leaves both quantities alone.
Restocking needs its own explicit operation.

## Why enforce this in PostgreSQL?

`findByProductId` returns `Optional<Inventory>`, so each lookup expects zero or
one row. A generated primary key makes each row's ID unique, but two rows can
still point to the same product. Two simultaneous requests can also both pass
a Java existence check before either writes.

The database enforces the rule during insertion. The exception handler maps
only a violation of `uk_inventory_product_id` to 409. Other integrity errors
retain the existing server error response.

## Existing PostgreSQL database

1. Back up the database and pause inventory writes. Open the correct
   `inventory_db` in pgAdmin and run `check-product-ids.sql`. It only reads rows.
2. If you see any rows, stop and reconcile them against stock receipts and
   outstanding reservations. Adding the quantities from duplicate requests can
   inflate stock. Deleting a row can lose reservations. Repeat the check until
   it returns no rows.
3. On an existing table without this constraint, run `unique-product-id.sql`
   once before starting the updated service. It changes the schema in one
   statement and fails if the data is still inconsistent. It does not edit rows.
4. Start the service and verify the behavior below.

For a fresh, empty database, the project's current Hibernate configuration
creates the table from the entity mapping. Skip the manual migration in that case.

## Verify on a disposable database

Use Java 21 and Maven. Set `DB_URL`, `DB_USERNAME` and `DB_PASSWORD` to point
to a dedicated PostgreSQL test database. From the repository root run
`mvn -f inventory-service/pom.xml test`. The Spring context can update the
schema even though the new test rolls back its inserts.

For a manual check, start Inventory on port 8082 with that test database.
Use an unused product ID and send the following JSON twice to `POST /inventory`.

```json
{"productId": 101, "quantity": 10}
```

Expect 201, then 409. `GET /inventory/101` should return 10 available and
0 reserved. To check that reservations survive a later duplicate, send
this JSON to `POST /inventory/reserve` once.

```json
{"productId": 101, "quantity": 2, "idempotencyKey": "reserve-101-demo"}
```

Repeat the original create. Expect 409 again. The next lookup should show
8 available and 2 reserved.
