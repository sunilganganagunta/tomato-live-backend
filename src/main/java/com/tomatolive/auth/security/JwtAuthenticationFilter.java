package com.tomatolive.auth.security;

import com.tomatolive.auth.domain.RoleName;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.authentication.WebAuthenticationDetailsSource;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.Arrays;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Component
public class JwtAuthenticationFilter extends OncePerRequestFilter {

    private static final Pattern TRACKING_PATH =
            Pattern.compile("^/api/orders/([0-9a-fA-F-]{36})/track$");
    private final JwtService jwtService;

    public JwtAuthenticationFilter(JwtService jwtService) {
        this.jwtService = jwtService;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        String token = extractToken(request);
        if (token != null && SecurityContextHolder.getContext().getAuthentication() == null) {
            try {
                Claims claims = jwtService.parseAndValidate(token);
                if (!isTokenAllowedForRequest(claims, request)) {
                    filterChain.doFilter(request, response);
                    return;
                }
                UUID userId = UUID.fromString(claims.getSubject());
                UUID actorId = UUID.fromString(claims.get("actorId", String.class));
                String email = claims.get("email", String.class);
                RoleName role = RoleName.valueOf(claims.get("role", String.class));

                AuthenticatedUser principal = new AuthenticatedUser(userId, actorId, email, "", role, true);
                UsernamePasswordAuthenticationToken auth =
                        new UsernamePasswordAuthenticationToken(principal, null, principal.getAuthorities());
                auth.setDetails(new WebAuthenticationDetailsSource().buildDetails(request));
                SecurityContextHolder.getContext().setAuthentication(auth);
            } catch (JwtException | IllegalArgumentException ignored) {
                // Invalid or expired JWT leaves SecurityContext unauthenticated; entry point handles 401
            }
        }
        filterChain.doFilter(request, response);
    }

    private String extractToken(HttpServletRequest request) {
        String header = request.getHeader("Authorization");
        if (header != null && header.startsWith("Bearer ")) {
            return header.substring(7).trim();
        }
        if (isTrackingRequest(request)) {
            jakarta.servlet.http.Cookie[] cookies = request.getCookies();
            if (cookies != null) {
                return Arrays.stream(cookies)
                        .filter(cookie -> "TOMATO_TRACKING".equals(cookie.getName()))
                        .map(jakarta.servlet.http.Cookie::getValue)
                        .findFirst()
                        .orElse(null);
            }
        }
        return null;
    }

    private boolean isTokenAllowedForRequest(Claims claims, HttpServletRequest request) {
        String tokenUse = claims.get("token_use", String.class);
        if (tokenUse == null) {
            return true;
        }
        if (!"tracking".equals(tokenUse) || !isTrackingRequest(request)) {
            return false;
        }
        Matcher matcher = TRACKING_PATH.matcher(request.getRequestURI());
        if (!matcher.matches()) {
            return false;
        }
        try {
            return UUID.fromString(matcher.group(1))
                    .equals(UUID.fromString(claims.get("track_order_id", String.class)));
        } catch (IllegalArgumentException ex) {
            return false;
        }
    }

    private boolean isTrackingRequest(HttpServletRequest request) {
        return "GET".equalsIgnoreCase(request.getMethod())
                && TRACKING_PATH.matcher(request.getRequestURI()).matches();
    }
}
