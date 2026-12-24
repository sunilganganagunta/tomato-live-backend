package com.tomatolive.eval;

import com.tomatolive.auth.domain.RoleEntity;
import com.tomatolive.auth.domain.RoleName;
import com.tomatolive.auth.domain.UserEntity;
import com.tomatolive.auth.repository.RoleRepository;
import com.tomatolive.auth.repository.UserRepository;
import com.tomatolive.auth.security.JwtService;
import com.tomatolive.common.exception.ApiException;
import com.tomatolive.common.util.GeoUtils;
import com.tomatolive.config.TomatoLiveProperties;
import com.tomatolive.customer.domain.CustomerEntity;
import com.tomatolive.customer.repository.CustomerRepository;
import com.tomatolive.eval.EvalActorsDtos.*;
import com.tomatolive.restaurant.domain.RestaurantEntity;
import com.tomatolive.restaurant.repository.RestaurantRepository;
import com.tomatolive.rider.domain.RiderEntity;
import com.tomatolive.rider.repository.RiderRepository;
import com.tomatolive.rider.service.RiderGeoService;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

@Service
public class EvalActorsService {

    private final TomatoLiveProperties properties;
    private final RoleRepository roleRepository;
    private final UserRepository userRepository;
    private final RiderRepository riderRepository;
    private final RestaurantRepository restaurantRepository;
    private final CustomerRepository customerRepository;
    private final RiderGeoService riderGeoService;
    private final PasswordEncoder passwordEncoder;
    private final JwtService jwtService;

    public EvalActorsService(TomatoLiveProperties properties,
                             RoleRepository roleRepository,
                             UserRepository userRepository,
                             RiderRepository riderRepository,
                             RestaurantRepository restaurantRepository,
                             CustomerRepository customerRepository,
                             RiderGeoService riderGeoService,
                             PasswordEncoder passwordEncoder,
                             JwtService jwtService) {
        this.properties = properties;
        this.roleRepository = roleRepository;
        this.userRepository = userRepository;
        this.riderRepository = riderRepository;
        this.restaurantRepository = restaurantRepository;
        this.customerRepository = customerRepository;
        this.riderGeoService = riderGeoService;
        this.passwordEncoder = passwordEncoder;
        this.jwtService = jwtService;
    }

    @Transactional
    public EvalActorsResponse generateActors(EvalActorsRequest request) {
        if (!properties.getEval().isActorsEnabled()) {
            throw new ApiException(HttpStatus.FORBIDDEN, "EVAL_DISABLED",
                    "Evaluation actor generation is disabled in this environment.");
        }

        double baseLat = request.near() != null && request.near().lat() != null ? request.near().lat() : 12.9716;
        double baseLng = request.near() != null && request.near().lng() != null ? request.near().lng() : 77.5946;
        GeoUtils.validateCoordinates(baseLat, baseLng);

        int riderCount = request.riders() != null ? request.riders() : 0;
        int restaurantCount = request.restaurants() != null ? request.restaurants() : 0;
        int customerCount = request.customers() != null ? request.customers() : 0;
        int capacity = request.riderCapacity() != null ? request.riderCapacity() : 2;

        RoleEntity riderRole = roleRepository.findByName(RoleName.RIDER.name()).orElseThrow();
        RoleEntity restaurantRole = roleRepository.findByName(RoleName.RESTAURANT.name()).orElseThrow();
        RoleEntity customerRole = roleRepository.findByName(RoleName.CUSTOMER.name()).orElseThrow();

        // Pre-hash once for batch speed while storing valid BCrypt hashes
        String sharedHash = passwordEncoder.encode("eval-pass-" + UUID.randomUUID());
        String batchTag = UUID.randomUUID().toString().substring(0, 8);
        Instant now = Instant.now();

        List<UserEntity> usersToSave = new ArrayList<>(riderCount + restaurantCount + customerCount);
        List<RiderEntity> ridersToSave = new ArrayList<>(riderCount);
        List<RestaurantEntity> restaurantsToSave = new ArrayList<>(restaurantCount);
        List<CustomerEntity> customersToSave = new ArrayList<>(customerCount);

        List<RiderActor> riderActors = new ArrayList<>(riderCount);
        List<RestaurantActor> restaurantActors = new ArrayList<>(restaurantCount);
        List<CustomerActor> customerActors = new ArrayList<>(customerCount);

        for (int i = 0; i < riderCount; i++) {
            UUID userId = UUID.randomUUID();
            UUID riderId = UUID.randomUUID();
            String email = "eval-rider-" + batchTag + "-" + i + "@tomatolive.test";
            double lat = jitter(baseLat, 0.015);
            double lng = jitter(baseLng, 0.015);

            usersToSave.add(buildUser(userId, email, sharedHash, riderRole, RoleName.RIDER));

            RiderEntity rider = new RiderEntity();
            rider.setId(riderId);
            rider.setUserId(userId);
            rider.setName("Eval Rider " + i);
            rider.setPhone("+9190000" + String.format("%05d", i % 100000));
            rider.setCapacity(capacity);
            rider.setActiveOrderCount(0);
            rider.setOnline(true);
            rider.setLastSeenAt(now);
            rider.setLastLocationTs(now);
            rider.setCurrentLat(lat);
            rider.setCurrentLng(lng);
            ridersToSave.add(rider);

            String token = jwtService.generateToken(userId, riderId, email, RoleName.RIDER);
            riderActors.add(new RiderActor(riderId, token, capacity));
        }

        for (int i = 0; i < restaurantCount; i++) {
            UUID userId = UUID.randomUUID();
            UUID restaurantId = UUID.randomUUID();
            String email = "eval-rest-" + batchTag + "-" + i + "@tomatolive.test";
            double lat = jitter(baseLat, 0.01);
            double lng = jitter(baseLng, 0.01);

            usersToSave.add(buildUser(userId, email, sharedHash, restaurantRole, RoleName.RESTAURANT));

            RestaurantEntity rest = new RestaurantEntity();
            rest.setId(restaurantId);
            rest.setUserId(userId);
            rest.setName("Eval Restaurant " + i);
            rest.setAddress("Sector " + (i + 1) + ", Test City");
            rest.setLat(lat);
            rest.setLng(lng);
            rest.setOpen(true);
            restaurantsToSave.add(rest);

            String token = jwtService.generateToken(userId, restaurantId, email, RoleName.RESTAURANT);
            restaurantActors.add(new RestaurantActor(restaurantId, token));
        }

        for (int i = 0; i < customerCount; i++) {
            UUID userId = UUID.randomUUID();
            UUID customerId = UUID.randomUUID();
            String email = "eval-cust-" + batchTag + "-" + i + "@tomatolive.test";
            double lat = jitter(baseLat, 0.015);
            double lng = jitter(baseLng, 0.015);

            usersToSave.add(buildUser(userId, email, sharedHash, customerRole, RoleName.CUSTOMER));

            CustomerEntity cust = new CustomerEntity();
            cust.setId(customerId);
            cust.setUserId(userId);
            cust.setName("Eval Customer " + i);
            cust.setPhone("+9180000" + String.format("%05d", i % 100000));
            cust.setDefaultLat(lat);
            cust.setDefaultLng(lng);
            customersToSave.add(cust);

            String token = jwtService.generateToken(userId, customerId, email, RoleName.CUSTOMER);
            customerActors.add(new CustomerActor(customerId, token));
        }

        userRepository.saveAll(usersToSave);
        riderRepository.saveAll(ridersToSave);
        restaurantRepository.saveAll(restaurantsToSave);
        customerRepository.saveAll(customersToSave);

        // Index all generated riders into Redis GEO immediately
        for (RiderEntity rider : ridersToSave) {
            riderGeoService.updateRiderGeo(rider.getId(), rider.getCurrentLat(), rider.getCurrentLng(), now);
        }

        return new EvalActorsResponse(riderActors, restaurantActors, customerActors);
    }

    public void requireProvisioningAccess(String suppliedSecret) {
        if (!properties.getEval().isActorsEnabled()) {
            throw new ApiException(HttpStatus.FORBIDDEN, "EVAL_DISABLED",
                    "Evaluation actor generation is disabled in this environment.");
        }
        String expectedSecret = properties.getEval().getActorsSecret();
        if (expectedSecret == null || expectedSecret.isBlank()
                || suppliedSecret == null
                || !MessageDigest.isEqual(expectedSecret.getBytes(StandardCharsets.UTF_8),
                suppliedSecret.getBytes(StandardCharsets.UTF_8))) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "EVAL_AUTH_REQUIRED",
                    "A valid X-Eval-Secret header is required.");
        }
    }

    private UserEntity buildUser(UUID id, String email, String hash, RoleEntity role, RoleName roleName) {
        UserEntity u = new UserEntity();
        u.setId(id);
        u.setEmail(email);
        u.setPasswordHash(hash);
        u.setRole(role);
        u.setRoleName(roleName);
        u.setActive(true);
        return u;
    }

    private double jitter(double base, double maxDelta) {
        return base + ThreadLocalRandom.current().nextDouble(-maxDelta, maxDelta);
    }
}
