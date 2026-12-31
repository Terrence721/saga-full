package com.example.saga.restaurant.repository;

import com.example.saga.restaurant.domain.InventoryItem;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

@DataJpaTest
class InventoryItemRepositoryTest {

    @Autowired
    private InventoryItemRepository inventoryItemRepository;

    @Test
    void findById_returnsItem_whenItExists() {
        InventoryItem item = InventoryItem.builder()
                .itemCode("MARGHERITA")
                .stockCount(10)
                .build();
        inventoryItemRepository.save(item);

        Optional<InventoryItem> found = inventoryItemRepository.findById("MARGHERITA");

        assertThat(found).isPresent();
        assertThat(found.get().getStockCount()).isEqualTo(10);
    }

    @Test
    void findById_returnsEmpty_whenItemCodeUnknown() {
        Optional<InventoryItem> found = inventoryItemRepository.findById("UNKNOWN");

        assertThat(found).isEmpty();
    }
}
