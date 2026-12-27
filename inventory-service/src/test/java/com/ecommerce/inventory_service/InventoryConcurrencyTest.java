package com.ecommerce.inventory_service;

import com.ecommerce.inventory_service.dto.AddInventoryRequest;
import com.ecommerce.inventory_service.dto.InventoryResponse;
import com.ecommerce.inventory_service.dto.ReserveInventoryRequest;
import com.ecommerce.inventory_service.exception.InsufficientStockException;
import com.ecommerce.inventory_service.service.InventoryService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
class InventoryConcurrencyTest {

    @Autowired
    private DataSource dataSource;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private InventoryService inventoryService;

    @Test
    void concurrentReservationsOfLastItemSucceedOnlyOnce() throws Exception {
        long productId = createInventory(1);
        try {
            List<Boolean> results = race(productId,
                    () -> reserve(productId, 1), () -> reserve(productId, 1));

            assertEquals(1, results.stream().filter(Boolean::booleanValue).count());
            assertQuantities(productId, 0, 1);
        } finally {
            deleteTestInventory(productId);
        }
    }

    @Test
    void concurrentReleasesCannotReleaseMoreThanReserved() throws Exception {
        long productId = createInventory(1);
        try {
            assertTrue(reserve(productId, 1));
            List<Boolean> results = race(productId,
                    () -> release(productId, 1), () -> release(productId, 1));

            assertEquals(1, results.stream().filter(Boolean::booleanValue).count());
            assertQuantities(productId, 1, 0);
        } finally {
            deleteTestInventory(productId);
        }
    }

    @Test
    void concurrentReserveAndReleasePreserveBothChanges() throws Exception {
        long productId = createInventory(10);
        try {
            assertTrue(reserve(productId, 5));
            List<Boolean> results = race(productId,
                    () -> reserve(productId, 2), () -> release(productId, 3));

            assertEquals(List.of(true, true), results);
            assertQuantities(productId, 6, 4);
        } finally {
            deleteTestInventory(productId);
        }
    }

    @Test
    void releasingMoreThanReservedLeavesStockUnchanged() {
        long productId = createInventory(10);
        try {
            assertTrue(reserve(productId, 2));
            assertThrows(InsufficientStockException.class,
                    () -> inventoryService.releaseInventory(request(productId, 3)));
            assertQuantities(productId, 8, 2);
        } finally {
            deleteTestInventory(productId);
        }
    }

    private List<Boolean> race(long productId, Callable<Boolean> first,
                               Callable<Boolean> second) throws Exception {
        ExecutorService workers = Executors.newFixedThreadPool(2);
        try (Connection blocker = dataSource.getConnection()) {
            blocker.setAutoCommit(false);
            try (PreparedStatement lock = blocker.prepareStatement(
                    "SELECT id FROM inventory WHERE product_id = ? FOR UPDATE")) {
                lock.setLong(1, productId);
                try (var rows = lock.executeQuery()) {
                    assertTrue(rows.next());
                }

                Future<Boolean> a = workers.submit(first);
                Future<Boolean> b = workers.submit(second);

                // Hold the row until both requests are blocked on database writes.
                // This exposes a read-modify-write race without arbitrary timing.
                waitForTwoBlockedUpdates();
                blocker.commit();
                return List.of(a.get(10, TimeUnit.SECONDS), b.get(10, TimeUnit.SECONDS));
            } finally {
                blocker.rollback();
            }
        } finally {
            workers.shutdownNow();
            assertTrue(workers.awaitTermination(10, TimeUnit.SECONDS));
        }
    }

    private void waitForTwoBlockedUpdates() throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (System.nanoTime() < deadline) {
            Integer count = jdbcTemplate.queryForObject("""
                    SELECT count(*) FROM pg_stat_activity
                    WHERE datname = current_database()
                      AND pid <> pg_backend_pid()
                      AND wait_event_type = 'Lock'
                      AND query ILIKE '%update%inventory%'
                    """, Integer.class);
            if (count != null && count >= 2) {
                return;
            }
            Thread.sleep(25);
        }
        fail("Both concurrent inventory updates did not reach the row lock");
    }

    private long createInventory(int quantity) {
        long productId = ThreadLocalRandom.current().nextLong(1, Long.MAX_VALUE);
        AddInventoryRequest request = new AddInventoryRequest();
        request.setProductId(productId);
        request.setQuantity(quantity);
        inventoryService.addInventory(request);
        return productId;
    }

    private void deleteTestInventory(long productId) {
        jdbcTemplate.update("DELETE FROM inventory WHERE product_id = ?", productId);
    }

    private boolean reserve(long productId, int quantity) {
        try {
            inventoryService.reserveInventory(request(productId, quantity));
            return true;
        } catch (InsufficientStockException ex) {
            return false;
        }
    }

    private boolean release(long productId, int quantity) {
        try {
            inventoryService.releaseInventory(request(productId, quantity));
            return true;
        } catch (InsufficientStockException ex) {
            return false;
        }
    }

    private ReserveInventoryRequest request(long productId, int quantity) {
        ReserveInventoryRequest request = new ReserveInventoryRequest();
        request.setProductId(productId);
        request.setQuantity(quantity);
        request.setIdempotencyKey(UUID.randomUUID().toString());
        return request;
    }

    private void assertQuantities(long productId, int available, int reserved) {
        InventoryResponse actual = inventoryService.getInventory(productId);
        assertEquals(available, actual.getAvailableQuantity());
        assertEquals(reserved, actual.getReservedQuantity());
    }
}
