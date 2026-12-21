package com.tomatolive.auth.service;

import com.tomatolive.auth.domain.RoleEntity;
import com.tomatolive.auth.domain.RoleName;
import com.tomatolive.auth.domain.UserEntity;
import com.tomatolive.auth.dto.AuthDtos.AuthResponse;
import com.tomatolive.auth.dto.AuthDtos.LoginRequest;
import com.tomatolive.auth.dto.AuthDtos.RegisterRequest;
import com.tomatolive.auth.repository.RoleRepository;
import com.tomatolive.auth.repository.UserRepository;
import com.tomatolive.auth.security.JwtService;
import com.tomatolive.common.exception.ApiException;
import com.tomatolive.common.util.GeoUtils;
import com.tomatolive.customer.domain.CustomerEntity;
import com.tomatolive.customer.repository.CustomerRepository;
import com.tomatolive.restaurant.domain.RestaurantEntity;
import com.tomatolive.restaurant.repository.RestaurantRepository;
import com.tomatolive.rider.domain.RiderEntity;
import com.tomatolive.rider.repository.RiderRepository;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

@Service
public class AuthService {

    private final UserRepository userRepository;
    private final RoleRepository roleRepository;
    private final CustomerRepository customerRepository;
    private final RestaurantRepository restaurantRepository;
    private final RiderRepository riderRepository;
    private final PasswordEncoder passwordEncoder;
    private final JwtService jwtService;

    public AuthService(UserRepository userRepository,
                       RoleRepository roleRepository,
                       CustomerRepository customerRepository,
                       RestaurantRepository restaurantRepository,
                       RiderRepository riderRepository,
                       PasswordEncoder passwordEncoder,
                       JwtService jwtService) {
        this.userRepository = userRepository;
        this.roleRepository = roleRepository;
        this.customerRepository = customerRepository;
        this.restaurantRepository = restaurantRepository;
        this.riderRepository = riderRepository;
        this.passwordEncoder = passwordEncoder;
        this.jwtService = jwtService;
    }

    @Transactional
    public AuthResponse register(RegisterRequest req) {
        String normalizedEmail = req.email().trim().toLowerCase();
        if (req.role() == RoleName.ADMIN) {
            throw new ApiException(HttpStatus.FORBIDDEN, "ADMIN_REGISTRATION_FORBIDDEN",
                    "ADMIN accounts cannot be self-registered via public signup.");
        }
        if (userRepository.existsByEmail(normalizedEmail)) {
            throw new ApiException(HttpStatus.CONFLICT, "EMAIL_ALREADY_EXISTS",
                    "An account with this email already exists.");
        }

        RoleEntity roleEntity = roleRepository.findByName(req.role().name())
                .orElseThrow(() -> new ApiException(HttpStatus.INTERNAL_SERVER_ERROR, "ROLE_NOT_FOUND",
                        "Role definition missing: " + req.role()));

        UUID userId = UUID.randomUUID();
        UserEntity user = new UserEntity();
        user.setId(userId);
        user.setEmail(normalizedEmail);
        user.setPasswordHash(passwordEncoder.encode(req.password()));
        user.setRole(roleEntity);
        user.setRoleName(req.role());
        user.setActive(true);
        userRepository.save(user);

        UUID actorId = switch (req.role()) {
            case CUSTOMER -> createCustomer(userId, req);
            case RESTAURANT -> createRestaurant(userId, req);
            case RIDER -> createRider(userId, req);
            case ADMIN -> userId;
        };

        String token = jwtService.generateToken(userId, actorId, normalizedEmail, req.role());
        return new AuthResponse(token, userId, actorId, req.role(), normalizedEmail);
    }

    @Transactional(readOnly = true)
    public AuthResponse login(LoginRequest req) {
        String normalizedEmail = req.email().trim().toLowerCase();
        UserEntity user = userRepository.findByEmail(normalizedEmail)
                .orElseThrow(() -> new ApiException(HttpStatus.UNAUTHORIZED, "INVALID_CREDENTIALS",
                        "Invalid email or password."));

        if (!user.isActive() || !passwordEncoder.matches(req.password(), user.getPasswordHash())) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "INVALID_CREDENTIALS",
                    "Invalid email or password.");
        }

        UUID actorId = resolveActorId(user);
        String token = jwtService.generateToken(user.getId(), actorId, user.getEmail(), user.getRoleName());
        return new AuthResponse(token, user.getId(), actorId, user.getRoleName(), user.getEmail());
    }

    private UUID createCustomer(UUID userId, RegisterRequest req) {
        if (req.lat() != null || req.lng() != null) {
            GeoUtils.validateCoordinates(req.lat(), req.lng());
        }
        CustomerEntity customer = new CustomerEntity();
        customer.setId(UUID.randomUUID());
        customer.setUserId(userId);
        customer.setName(req.name().trim());
        customer.setPhone(req.phone());
        customer.setDefaultLat(req.lat());
        customer.setDefaultLng(req.lng());
        customerRepository.save(customer);
        return customer.getId();
    }

    private UUID createRestaurant(UUID userId, RegisterRequest req) {
        GeoUtils.validateCoordinates(req.lat(), req.lng());
        RestaurantEntity restaurant = new RestaurantEntity();
        restaurant.setId(UUID.randomUUID());
        restaurant.setUserId(userId);
        restaurant.setName(req.name().trim());
        restaurant.setAddress(req.address());
        restaurant.setLat(req.lat());
        restaurant.setLng(req.lng());
        restaurant.setOpen(true);
        restaurantRepository.save(restaurant);
        return restaurant.getId();
    }

    private UUID createRider(UUID userId, RegisterRequest req) {
        RiderEntity rider = new RiderEntity();
        rider.setId(UUID.randomUUID());
        rider.setUserId(userId);
        rider.setName(req.name().trim());
        rider.setPhone(req.phone());
        rider.setCapacity(req.capacity() != null ? req.capacity() : 2);
        rider.setActiveOrderCount(0);
        rider.setOnline(false);
        riderRepository.save(rider);
        return rider.getId();
    }

    private UUID resolveActorId(UserEntity user) {
        return switch (user.getRoleName()) {
            case CUSTOMER -> customerRepository.findByUserId(user.getId())
                    .map(CustomerEntity::getId)
                    .orElseThrow(() -> new ApiException(HttpStatus.INTERNAL_SERVER_ERROR, "ACTOR_MISSING", "Customer profile missing."));
            case RESTAURANT -> restaurantRepository.findByUserId(user.getId())
                    .map(RestaurantEntity::getId)
                    .orElseThrow(() -> new ApiException(HttpStatus.INTERNAL_SERVER_ERROR, "ACTOR_MISSING", "Restaurant profile missing."));
            case RIDER -> riderRepository.findByUserId(user.getId())
                    .map(RiderEntity::getId)
                    .orElseThrow(() -> new ApiException(HttpStatus.INTERNAL_SERVER_ERROR, "ACTOR_MISSING", "Rider profile missing."));
            case ADMIN -> user.getId();
        };
    }
}
