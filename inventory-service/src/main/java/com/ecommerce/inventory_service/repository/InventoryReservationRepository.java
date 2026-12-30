package com.ecommerce.inventory_service.repository;

import com.ecommerce.inventory_service.entity.InventoryReservation;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

import java.util.Optional;

public interface InventoryReservationRepository extends Repository<InventoryReservation, String> {

    Optional<InventoryReservation> findById(String idempotencyKey);

    @Modifying
    @Query(value = """
            INSERT INTO inventory_reservation (idempotency_key, product_id, quantity, status)
            VALUES (:key, :productId, :quantity, 'RESERVED')
            ON CONFLICT (idempotency_key) DO NOTHING
            """, nativeQuery = true)
    int insertIfAbsent(@Param("key") String idempotencyKey, @Param("productId") Long productId,
                       @Param("quantity") Integer quantity);

    @Modifying
    @Query(value = """
            UPDATE inventory_reservation
            SET status = 'RELEASED'
            WHERE idempotency_key = :key
              AND product_id = :productId
              AND quantity = :quantity
              AND status = 'RESERVED'
            """, nativeQuery = true)
    int releaseIfReserved(@Param("key") String idempotencyKey, @Param("productId") Long productId,
                          @Param("quantity") Integer quantity);
}
