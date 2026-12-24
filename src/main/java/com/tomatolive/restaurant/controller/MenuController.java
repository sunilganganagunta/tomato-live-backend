package com.tomatolive.restaurant.controller;

import com.tomatolive.auth.security.AuthenticatedUser;
import com.tomatolive.auth.security.SecurityUtils;
import com.tomatolive.restaurant.dto.MenuDtos.MenuItemRequest;
import com.tomatolive.restaurant.dto.MenuDtos.MenuItemResponse;
import com.tomatolive.restaurant.dto.MenuDtos.RestaurantResponse;
import com.tomatolive.restaurant.service.MenuService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/restaurants")
public class MenuController {

    private final MenuService menuService;

    public MenuController(MenuService menuService) {
        this.menuService = menuService;
    }

    @GetMapping
    public ResponseEntity<List<RestaurantResponse>> listRestaurants() {
        return ResponseEntity.ok(menuService.listRestaurants());
    }

    @GetMapping("/{restaurantId}/menu")
    public ResponseEntity<List<MenuItemResponse>> listMenu(@PathVariable UUID restaurantId) {
        return ResponseEntity.ok(menuService.listAvailableItems(restaurantId));
    }

    @GetMapping("/{restaurantId}/menu/manage")
    public ResponseEntity<List<MenuItemResponse>> listMenuForManagement(@PathVariable UUID restaurantId) {
        AuthenticatedUser caller = SecurityUtils.currentUser();
        return ResponseEntity.ok(menuService.listAllItemsForOwner(restaurantId, caller));
    }

    @PostMapping("/{restaurantId}/menu")
    public ResponseEntity<MenuItemResponse> createMenuItem(
            @PathVariable UUID restaurantId,
            @Valid @RequestBody MenuItemRequest request) {
        AuthenticatedUser caller = SecurityUtils.currentUser();
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(menuService.createItem(restaurantId, request, caller));
    }

    @PutMapping("/{restaurantId}/menu/{itemId}")
    public ResponseEntity<MenuItemResponse> updateMenuItem(
            @PathVariable UUID restaurantId,
            @PathVariable UUID itemId,
            @Valid @RequestBody MenuItemRequest request) {
        AuthenticatedUser caller = SecurityUtils.currentUser();
        return ResponseEntity.ok(menuService.updateItem(restaurantId, itemId, request, caller));
    }
}
