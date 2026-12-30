package com.ecommerce.inventory_service.service;

import com.ecommerce.inventory_service.dto.AddInventoryRequest;
import com.ecommerce.inventory_service.dto.InventoryResponse;
import com.ecommerce.inventory_service.dto.ReserveInventoryRequest;
import com.ecommerce.inventory_service.entity.Inventory;
import com.ecommerce.inventory_service.entity.InventoryReservation;
import com.ecommerce.inventory_service.exception.ProductNotFoundException;
import com.ecommerce.inventory_service.exception.InsufficientStockException;
import com.ecommerce.inventory_service.exception.ReservationConflictException;
import com.ecommerce.inventory_service.exception.ReservationNotFoundException;
import com.ecommerce.inventory_service.repository.InventoryRepository;
import com.ecommerce.inventory_service.repository.InventoryReservationRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;

@Service
@RequiredArgsConstructor

public class InventoryServiceImp implements InventoryService{

    private final InventoryRepository inventoryRepository;
    private final InventoryReservationRepository reservationRepository;

    @Override
    public InventoryResponse addInventory( AddInventoryRequest request ){

        Inventory inventory = Inventory.builder()
                .productId(request.getProductId())
                .availableQuantity(request.getQuantity())
                .reservedQuantity(0)
                .createdAt(LocalDateTime.now())
                .updatedAt(LocalDateTime.now())
                .build();

        Inventory savedInventory = inventoryRepository.save(inventory);

        return mapToResponse(savedInventory);
    }

    @Override
    public InventoryResponse getInventory(Long productId){

        Inventory inventory = inventoryRepository.findByProductId(productId)
                .orElseThrow( () ->
                        new ProductNotFoundException("Product not found with id : " + productId));
        return mapToResponse(inventory);
    }

    @Override
    @Transactional
    public InventoryResponse reserveInventory(ReserveInventoryRequest request){
        int insertedRows = reservationRepository.insertIfAbsent(
                request.getIdempotencyKey(), request.getProductId(), request.getQuantity());
        if (insertedRows == 0) {
            InventoryReservation reservation = findMatchingReservation(request);
            if (reservation.getStatus() == InventoryReservation.Status.RELEASED) {
                throw new ReservationConflictException("Reservation has already been released");
            }
            return getInventory(request.getProductId());
        }

        int updatedRows = inventoryRepository.reserveStock(
                request.getProductId(), request.getQuantity(), LocalDateTime.now());
        return responseAfterUpdate(request.getProductId(), updatedRows,
                "Insufficient stock for product id: " + request.getProductId());
    }

    @Override
    @Transactional
    public InventoryResponse releaseInventory(ReserveInventoryRequest request) {
        findMatchingReservation(request);
        int releasedRows = reservationRepository.releaseIfReserved(
                request.getIdempotencyKey(), request.getProductId(), request.getQuantity());
        if (releasedRows == 0) {
            return getInventory(request.getProductId());
        }

        int updatedRows = inventoryRepository.releaseStock(
                request.getProductId(), request.getQuantity(), LocalDateTime.now());
        return responseAfterUpdate(request.getProductId(), updatedRows,
                "Insufficient reserved stock for product id: " + request.getProductId());
    }

    private InventoryReservation findMatchingReservation(ReserveInventoryRequest request) {
        InventoryReservation reservation = reservationRepository.findById(request.getIdempotencyKey())
                .orElseThrow(() -> new ReservationNotFoundException("Reservation not found"));
        if (!reservation.getProductId().equals(request.getProductId())
                || !reservation.getQuantity().equals(request.getQuantity())) {
            throw new ReservationConflictException(
                    "Idempotency key is already assigned to a different product or quantity");
        }
        return reservation;
    }

    private InventoryResponse responseAfterUpdate(Long productId, int updatedRows,
                                                   String insufficientStockMessage) {
        // The lookup preserves the existing 404 response for a missing product.
        InventoryResponse response = getInventory(productId);
        if (updatedRows == 0) {
            throw new InsufficientStockException(insufficientStockMessage);
        }
        if (updatedRows != 1) {
            throw new IllegalStateException("Expected exactly one inventory record per product");
        }
        return response;
    }

    private InventoryResponse mapToResponse(Inventory inventory){

        return InventoryResponse.builder()
                .inventoryId(inventory.getId())
                .productId(inventory.getProductId())
                .availableQuantity(inventory.getAvailableQuantity())
                .reservedQuantity(inventory.getReservedQuantity())
                .build();
    }





}
