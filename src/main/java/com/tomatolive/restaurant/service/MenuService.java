package com.tomatolive.restaurant.service;

import com.tomatolive.auth.domain.RoleName;
import com.tomatolive.auth.security.AuthenticatedUser;
import com.tomatolive.common.exception.ApiException;
import com.tomatolive.restaurant.domain.MenuItemEntity;
import com.tomatolive.restaurant.domain.RestaurantEntity;
import com.tomatolive.restaurant.dto.MenuDtos.MenuItemRequest;
import com.tomatolive.restaurant.dto.MenuDtos.MenuItemResponse;
import com.tomatolive.restaurant.dto.MenuDtos.RestaurantResponse;
import com.tomatolive.restaurant.repository.MenuItemRepository;
import com.tomatolive.restaurant.repository.RestaurantRepository;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.UUID;

@Service
public class MenuService {

    private static final BigDecimal MAX_PRICE = new BigDecimal("9999999999.99");

    private final RestaurantRepository restaurantRepository;
    private final MenuItemRepository menuItemRepository;

    public MenuService(RestaurantRepository restaurantRepository, MenuItemRepository menuItemRepository) {
        this.restaurantRepository = restaurantRepository;
        this.menuItemRepository = menuItemRepository;
    }

    @Transactional(readOnly = true)
    public List<RestaurantResponse> listRestaurants() {
        return restaurantRepository.findByOpenTrueOrderByNameAsc().stream()
                .map(restaurant -> new RestaurantResponse(
                        restaurant.getId(), restaurant.getName(), restaurant.getAddress(),
                        restaurant.getLat(), restaurant.getLng(), restaurant.isOpen()))
                .toList();
    }

    @Transactional(readOnly = true)
    public List<MenuItemResponse> listAvailableItems(UUID restaurantId) {
        requireRestaurant(restaurantId);
        return menuItemRepository.findByRestaurantIdAndAvailableTrueOrderByNameAsc(restaurantId).stream()
                .map(MenuService::toResponse)
                .toList();
    }

    @Transactional(readOnly = true)
    public List<MenuItemResponse> listAllItemsForOwner(UUID restaurantId, AuthenticatedUser caller) {
        RestaurantEntity restaurant = requireRestaurant(restaurantId);
        requireManager(restaurant, caller);
        return menuItemRepository.findByRestaurantIdOrderByNameAsc(restaurantId).stream()
                .map(MenuService::toResponse)
                .toList();
    }

    @Transactional
    public MenuItemResponse createItem(UUID restaurantId, MenuItemRequest request, AuthenticatedUser caller) {
        RestaurantEntity restaurant = requireRestaurant(restaurantId);
        requireManager(restaurant, caller);
        MenuItemEntity item = new MenuItemEntity();
        item.setId(UUID.randomUUID());
        item.setRestaurantId(restaurantId);
        applyRequest(item, request, true);
        return toResponse(menuItemRepository.save(item));
    }

    @Transactional
    public MenuItemResponse updateItem(UUID restaurantId, UUID itemId,
                                       MenuItemRequest request, AuthenticatedUser caller) {
        RestaurantEntity restaurant = requireRestaurant(restaurantId);
        requireManager(restaurant, caller);
        MenuItemEntity item = menuItemRepository.findByIdAndRestaurantId(itemId, restaurantId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "MENU_ITEM_NOT_FOUND",
                        "Menu item not found."));
        applyRequest(item, request, false);
        return toResponse(menuItemRepository.save(item));
    }

    private RestaurantEntity requireRestaurant(UUID restaurantId) {
        return restaurantRepository.findById(restaurantId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "RESTAURANT_NOT_FOUND",
                        "Restaurant not found."));
    }

    private void requireManager(RestaurantEntity restaurant, AuthenticatedUser caller) {
        if (caller.getRole() != RoleName.ADMIN &&
                (caller.getRole() != RoleName.RESTAURANT ||
                        !restaurant.getId().equals(caller.getActorId()))) {
            throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN",
                    "Only the restaurant owner or an administrator can manage this menu.");
        }
    }

    private void applyRequest(MenuItemEntity item, MenuItemRequest request, boolean creating) {
        BigDecimal normalizedPrice = request.price().setScale(2, RoundingMode.HALF_UP);
        if (normalizedPrice.compareTo(MAX_PRICE) > 0) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_MENU_PRICE",
                    "Menu item price exceeds the supported amount.");
        }
        item.setName(request.name().trim());
        item.setDescription(request.description() == null ? "" : request.description().trim());
        item.setPrice(normalizedPrice);
        if (request.available() != null) {
            item.setAvailable(request.available());
        } else if (creating) {
            item.setAvailable(true);
        }
    }

    private static MenuItemResponse toResponse(MenuItemEntity item) {
        return new MenuItemResponse(
                item.getId(), item.getRestaurantId(), item.getName(), item.getDescription(),
                item.getPrice(), item.isAvailable(), item.getCreatedAt(), item.getUpdatedAt());
    }
}
