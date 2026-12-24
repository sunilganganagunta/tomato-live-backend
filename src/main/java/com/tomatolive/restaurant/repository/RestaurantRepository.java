package com.tomatolive.restaurant.repository;

import com.tomatolive.restaurant.domain.RestaurantEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;
import java.util.List;
import java.util.UUID;

public interface RestaurantRepository extends JpaRepository<RestaurantEntity, UUID> {
    Optional<RestaurantEntity> findByUserId(UUID userId);
    List<RestaurantEntity> findByOpenTrueOrderByNameAsc();
}
