package com.tomatolive.auth.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.tomatolive.auth.domain.RoleName;
import jakarta.validation.constraints.*;

import java.util.UUID;

public final class AuthDtos {

    private AuthDtos() {}

    public record RegisterRequest(
            @NotBlank(message = "Email is required")
            @Email(message = "Email must be valid")
            String email,

            @NotBlank(message = "Password is required")
            @Size(min = 6, max = 128, message = "Password must be 6-128 characters")
            String password,

            @NotBlank(message = "Name is required")
            String name,

            @NotNull(message = "Role is required")
            RoleName role,

            String phone,
            String address,
            Double lat,
            Double lng,

            @Min(value = 1, message = "Rider capacity must be at least 1")
            @Max(value = 10, message = "Rider capacity must be at most 10")
            Integer capacity
    ) {}

    public record LoginRequest(
            @NotBlank(message = "Email is required")
            @Email(message = "Email must be valid")
            String email,

            @NotBlank(message = "Password is required")
            String password
    ) {}

    public record AuthResponse(
            String token,
            @JsonProperty("user_id") UUID userId,
            @JsonProperty("actor_id") UUID actorId,
            RoleName role,
            String email
    ) {}
}
