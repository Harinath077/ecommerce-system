# Two buyers, one item left

Product `101` has **1 available** and **0 reserved**. Two buyers each request one
unit through `POST /inventory/reserve`. Either buyer can win, but only one
should receive a reservation confirmation.

**The subtle bug** was that the database could show the correct final counts
even when the service confirmed both requests. To catch it, check the responses
as well as the inventory row.

<details>
<summary>View the one-page comparison</summary>

<p align="center">
  <a href="images/last-item.png"><img src="images/last-item.png" width="400" alt="Before the fix, both buyers could get a confirmation. After the fix, one reserves the item and the other gets an out-of-stock response."></a>
</p>

</details>

## Before the fix

The service loaded the inventory row, checked the quantity in Java, then saved
the new counts. In this example, both requests read the row before either
writes. Each calculates the same result from its own copy.

![Both requests read one available unit. A saves zero available and one reserved. B overwrites those counts with the same values. Both return HTTP 200.](images/lost-update.svg)

This is a **lost update**. B's write overwrites A's work. The stock never
goes negative, yet two buyers have been promised the same unit.

## How the conditional update works

[InventoryRepository.reserveStock](../src/main/java/com/ecommerce/inventory_service/repository/InventoryRepository.java)
checks availability and moves the quantity from available to reserved in one
JPQL statement.

```sql
UPDATE Inventory i
SET i.availableQuantity = i.availableQuantity - :quantity,
    i.reservedQuantity = i.reservedQuantity + :quantity,
    i.updatedAt = :updatedAt
WHERE i.productId = :productId
  AND i.availableQuantity >= :quantity
```

![A updates the inventory row. B waits for A to commit. PostgreSQL checks the remaining quantity again and updates zero rows for B. A gets HTTP 200 and B gets HTTP 400.](images/atomic-update.svg)

At PostgreSQL's default `READ COMMITTED` isolation level, A locks the row
when it updates it. If B tries to update that row while A holds the lock,
B waits. Once A commits, PostgreSQL checks B's condition against the new
row. There are now **0 available** and B needs **1**, so B updates zero rows.

[InventoryServiceImp](../src/main/java/com/ecommerce/inventory_service/service/InventoryServiceImp.java)
uses the affected row count and a lookup in the same `@Transactional` method.
The [exception handler](../src/main/java/com/ecommerce/inventory_service/exception/GlobalExceptionHandler.java)
maps the failures to HTTP responses.

| Rows updated | Product lookup | Reservation response |
| --- | --- | --- |
| 1 | Found | `200 OK` with the updated counts |
| 0 | Found | `400 Bad Request` for insufficient stock |
| 0 | Missing | `404 Not Found` for an unknown product |

The release operation moves stock in the opposite direction. Its condition
is `i.reservedQuantity >= :quantity`, so a release cannot exceed the reserved
total. The [controller](../src/main/java/com/ecommerce/inventory_service/controller/InventoryController.java)
validates that quantities are positive.

<details>
<summary>Spring Data JPA and database setup</summary>

- `@Modifying` tells Spring Data to execute an update. The repository flushes
  pending changes before the query and clears managed entities afterwards
  so the lookup reads fresh counts. Bulk updates bypass entity callbacks,
  so both queries set `updatedAt` explicitly.
- A unique constraint on `product_id` prevents two inventory rows for the
  same product. A duplicate create returns `409 Conflict`. This is a separate
  safeguard from the quantity check. For an existing database, follow the
  [migration instructions](../sql/README.md). Fresh databases use the
  Hibernate entity mapping.

</details>

## Reproduce the race

Use Java 21, Maven and a **disposable PostgreSQL database**. Set `DB_URL`,
`DB_USERNAME` and `DB_PASSWORD` for that database. Run the following from
the repository root.

```bash
# Run only the last-item regression test
mvn -f inventory-service/pom.xml -Dtest=InventoryConcurrencyTest#concurrentReservationsOfLastItemSucceedOnlyOnce test

# Run all inventory tests
mvn -f inventory-service/pom.xml test
```

[InventoryConcurrencyTest](../src/test/java/com/ecommerce/inventory_service/InventoryConcurrencyTest.java)
holds the row with `SELECT ... FOR UPDATE` on a separate connection. It starts
two workers and waits until both updates are blocked before releasing the
lock. This forces the requests to overlap. The test calls the service directly
and checks **exactly one success** as well as **0 available and 1 reserved**.

The same test class covers these stock changes. Each pair lists
`(available, reserved)`.

| Starting counts | Operations | Expected outcome | Final counts |
| --- | --- | --- | --- |
| (1, 0) | Two concurrent reservations of 1 | One succeeds | (0, 1) |
| (0, 1) | Two concurrent releases of 1 | One succeeds | (1, 0) |
| (5, 5) | Reserve 2 and release 3 concurrently | Both succeed | (6, 4) |
| (8, 2) | Release 3 | Rejected, counts unchanged | (8, 2) |

### Try it over HTTP

With the inventory service running on port `8082` against a disposable
database, run this Bash example with curl. It creates a fresh product and
starts two requests in the background. If the product ID already exists,
creation fails and the example stops.

```bash
(
  set -e
  base=http://localhost:8082/inventory
  product=$(date +%s)
  curl -fsS -o /dev/null -H 'Content-Type: application/json' \
    -d "{\"productId\":$product,\"quantity\":1}" "$base"

  reserve() {
    curl -sS -o /dev/null -w "$1 HTTP %{http_code}\\n" \
      -H 'Content-Type: application/json' \
      -d "{\"productId\":$product,\"quantity\":1,\"idempotencyKey\":\"$1-$product\"}" \
      "$base/reserve"
  }

  reserve A & first=$!
  reserve B & second=$!
  wait "$first"
  wait "$second"
  curl -fsS "$base/$product"
  echo
)
```

Expect one `200` and one `400` in either order. The final response should
include `"availableQuantity":0` and `"reservedQuantity":1`. A manual run can
finish sequentially, so use the integration test to force the overlap.

## Scope

The service tracks aggregate stock per product. It does not record which
order owns a reservation or deduplicate reserve and release requests, even
though the request includes an `idempotencyKey`. Automatic retries still need
per-order reservation records and idempotency handling. Order and payment
processing are outside this example.
