package com.ecommerce.inventory_service.repository;

import com.ecommerce.inventory_service.entity.Inventory;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.Optional;

public interface InventoryRepository extends JpaRepository<Inventory, Long> {

    Optional<Inventory> findByProductId(Long productId);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            UPDATE Inventory i
            SET i.availableQuantity = i.availableQuantity - :quantity,
                i.reservedQuantity = i.reservedQuantity + :quantity,
                i.updatedAt = :updatedAt
            WHERE i.productId = :productId
              AND i.availableQuantity >= :quantity
            """)
    int reserveStock(@Param("productId") Long productId, @Param("quantity") Integer quantity,
                     @Param("updatedAt") LocalDateTime updatedAt);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            UPDATE Inventory i
            SET i.availableQuantity = i.availableQuantity + :quantity,
                i.reservedQuantity = i.reservedQuantity - :quantity,
                i.updatedAt = :updatedAt
            WHERE i.productId = :productId
              AND i.reservedQuantity >= :quantity
            """)
    int releaseStock(@Param("productId") Long productId, @Param("quantity") Integer quantity,
                     @Param("updatedAt") LocalDateTime updatedAt);
}
