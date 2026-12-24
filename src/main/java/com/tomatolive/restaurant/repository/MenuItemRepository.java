package com.tomatolive.restaurant.repository;

import com.tomatolive.restaurant.domain.MenuItemEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface MenuItemRepository extends JpaRepository<MenuItemEntity, UUID> {

    List<MenuItemEntity> findByRestaurantIdAndAvailableTrueOrderByNameAsc(UUID restaurantId);

    List<MenuItemEntity> findByRestaurantIdOrderByNameAsc(UUID restaurantId);

    List<MenuItemEntity> findByRestaurantIdAndIdInAndAvailableTrue(UUID restaurantId, Collection<UUID> ids);

    Optional<MenuItemEntity> findByIdAndRestaurantId(UUID id, UUID restaurantId);
}
