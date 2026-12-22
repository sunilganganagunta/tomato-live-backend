package com.tomatolive.config;

import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;

/**
 * Turns host-provider connection strings into the host, port, user, and password
 * this application already reads.
 *
 * <p>Render and Railway give a database URL like
 * {@code postgresql://user:password@host:5432/dbname?sslmode=require}.
 * Spring needs {@code jdbc:postgresql://host:5432/dbname?sslmode=require}
 * plus a separate username and password. The same class reads {@code redis://}
 * and {@code rediss://} URLs.
 *
 * <p>A JDBC URL or a blank value is left alone, so local {@code .env} files
 * and {@code docker-compose.yml} keep working without this translation.
 */
public final class CloudServiceUrls {

    private CloudServiceUrls() {}

    public record JdbcTarget(String jdbcUrl, String username, String password) {}

    public record RedisTarget(String host, int port, String password, boolean ssl) {}

    public static JdbcTarget toJdbc(String rawUrl) {
        if (rawUrl == null || rawUrl.isBlank() || rawUrl.startsWith("jdbc:")) {
            return null;
        }
        String trimmed = rawUrl.trim();
        if (!trimmed.startsWith("postgres://") && !trimmed.startsWith("postgresql://")) {
            return null;
        }
        URI uri = URI.create("https://" + trimmed.replaceFirst("^postgres(ql)?://", ""));
        String database = uri.getPath() == null ? "" : uri.getPath().replaceFirst("^/", "");
        if (database.isBlank() || uri.getHost() == null) {
            throw new IllegalArgumentException("DATABASE_URL must include a host and a database name.");
        }
        int port = uri.getPort() == -1 ? 5432 : uri.getPort();
        String query = uri.getRawQuery();
        String jdbcUrl = "jdbc:postgresql://" + uri.getHost() + ":" + port + "/" + database
                + (query == null || query.isBlank() ? "" : "?" + query);
        String[] userAndPassword = splitUserInfo(uri.getRawUserInfo());
        return new JdbcTarget(jdbcUrl, userAndPassword[0], userAndPassword[1]);
    }

    public static RedisTarget toRedis(String rawUrl) {
        if (rawUrl == null || rawUrl.isBlank()) {
            return null;
        }
        String trimmed = rawUrl.trim();
        boolean rediss = trimmed.startsWith("rediss://");
        if (!rediss && !trimmed.startsWith("redis://")) {
            return null;
        }
        URI uri = URI.create("https://" + trimmed.replaceFirst("^rediss?://", ""));
        if (uri.getHost() == null) {
            throw new IllegalArgumentException("REDIS_URL must include a host.");
        }
        int port = uri.getPort() == -1 ? 6379 : uri.getPort();
        String password = splitUserInfo(uri.getRawUserInfo())[1];
        boolean ssl = rediss || (uri.getRawQuery() != null && uri.getRawQuery().contains("ssl=true"));
        return new RedisTarget(uri.getHost(), port, password, ssl);
    }

    private static String[] splitUserInfo(String rawUserInfo) {
        if (rawUserInfo == null || rawUserInfo.isEmpty()) {
            return new String[] {null, null};
        }
        int colon = rawUserInfo.indexOf(':');
        if (colon < 0) {
            return new String[] {decode(rawUserInfo), null};
        }
        String user = rawUserInfo.substring(0, colon);
        String password = rawUserInfo.substring(colon + 1);
        return new String[] {user.isEmpty() ? null : decode(user), decode(password)};
    }

    private static String decode(String value) {
        return URLDecoder.decode(value, StandardCharsets.UTF_8);
    }
}
