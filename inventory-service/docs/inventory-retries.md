# Retry an inventory request

Inventory Service tracks each reservation in PostgreSQL by its
`idempotencyKey`. Start with 10 available units. A request to reserve 3
commits both the reservation row and the updated balance of 7. A retry with
the same key and payload returns the current stock balance. It uses the
reservation row to skip a second stock update.

## API behavior

Use one unique key per reservation. Send that key, product ID and quantity
for every retry of `POST /inventory/reserve`. Send the same fields to
`POST /inventory/release` to release all the units held by that reservation.

| Request | Result |
| --- | --- |
| Reserve with a new key and enough stock | 200, stock reserved once |
| Repeat an active reservation with the same payload | 200, current stock counts |
| Release an active reservation with matching fields | 200, stock restored once |
| Repeat a completed release with matching fields | 200, current stock counts |
| Reuse a key with another product or quantity | 409 |
| Reserve again using a released key | 409 |
| Release using an unknown key | 404 |

PostgreSQL's primary key handles simultaneous attempts to insert the same
key. The second insert waits for the first transaction and skips its write
if that transaction commits. The release query similarly requires the
reservation to be in the `RESERVED` state before changing it to `RELEASED`.
Each operation commits its reservation change and quantity change together.
If the stock update fails, the matching key insert or status change rolls
back. A later retry can then attempt the operation again.

## Database setup

Use the [product ID migration](../sql/README.md) first if your database lacks
the existing constraint on `inventory.product_id`.

For an existing database, stop writes and finish or reconcile reservations
from the old version before running
[`create-inventory-reservation.sql`](../sql/create-inventory-reservation.sql).
Old aggregate stock counts lack the request keys needed to identify their
owners. The migration stops when it finds outstanding stock and preserves
the existing counts. A fresh database can use the current Hibernate setup
to create both tables.
