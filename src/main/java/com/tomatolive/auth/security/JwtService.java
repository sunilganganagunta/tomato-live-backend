package com.tomatolive.auth.security;

import com.tomatolive.auth.domain.RoleName;
import com.tomatolive.config.TomatoLiveProperties;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtParser;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.springframework.stereotype.Service;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.util.Date;
import java.util.UUID;

@Service
public class JwtService {

    private final SecretKey signingKey;
    private final JwtParser jwtParser;
    private final long expirationMs;

    public JwtService(TomatoLiveProperties properties) {
        String secret = properties.getSecurity().getJwtSecret();
        if (secret == null || secret.getBytes(StandardCharsets.UTF_8).length < 32) {
            throw new IllegalStateException("JWT_SECRET must be at least 32 characters long.");
        }
        this.signingKey = Keys.hmacShaKeyFor(secret.getBytes(StandardCharsets.UTF_8));
        this.jwtParser = Jwts.parser().verifyWith(signingKey).build();
        this.expirationMs = properties.getSecurity().getJwtExpirationMs();
    }

    public String generateToken(UUID userId, UUID actorId, String email, RoleName role) {
        Date now = new Date();
        Date expiry = new Date(now.getTime() + expirationMs);
        return Jwts.builder()
                .subject(userId.toString())
                .claim("actorId", actorId.toString())
                .claim("email", email)
                .claim("role", role.name())
                .issuedAt(now)
                .expiration(expiry)
                .signWith(signingKey)
                .compact();
    }

    public String generateTrackingToken(AuthenticatedUser user, UUID orderId, long expirationMs) {
        Date now = new Date();
        Date expiry = new Date(Math.addExact(now.getTime(), expirationMs));
        return Jwts.builder()
                .subject(user.getUserId().toString())
                .claim("actorId", user.getActorId().toString())
                .claim("email", user.getEmail())
                .claim("role", user.getRole().name())
                .claim("token_use", "tracking")
                .claim("track_order_id", orderId.toString())
                .issuedAt(now)
                .expiration(expiry)
                .signWith(signingKey)
                .compact();
    }

    public Claims parseAndValidate(String token) {
        return jwtParser
                .parseSignedClaims(token)
                .getPayload();
    }
}
