package com.tomatolive;

import com.tomatolive.auth.domain.RoleEntity;
import com.tomatolive.auth.domain.RoleName;
import com.tomatolive.auth.repository.RoleRepository;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.connection.RedisConnection;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.core.GeoOperations;
import org.springframework.data.redis.core.StreamOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.test.context.ActiveProfiles;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Base test configuration using in-memory H2 (PostgreSQL mode) and mocked Redis operations
 * so the full Spring context, security, JPA transactions, and concurrency tests run fast
 * even in environments without a running Docker daemon.
 * Note: RiderGeoService automatically falls back to PostgreSQL/H2 rider coordinates when
 * Redis returns empty, so nearest-rider dispatch works end-to-end in tests too!
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Import(BaseIntegrationTest.TestHttpConfig.class)
public abstract class BaseIntegrationTest {

    @TestConfiguration
    static class TestHttpConfig {
        @Bean
        RestTemplateBuilder restTemplateBuilder() {
            return new RestTemplateBuilder()
                    .requestFactory(JdkClientHttpRequestFactory.class);
        }
    }

    @MockBean
    protected StringRedisTemplate stringRedisTemplate;

    @MockBean
    protected RedisConnectionFactory redisConnectionFactory;

    @Autowired
    protected RoleRepository roleRepository;

    @SuppressWarnings("unchecked")
    @BeforeEach
    void setupBaseTestInfrastructure() {
        GeoOperations<String, String> geoOps = mock(GeoOperations.class);
        ValueOperations<String, String> valueOps = mock(ValueOperations.class);
        StreamOperations<String, Object, Object> streamOps = mock(StreamOperations.class);
        RedisConnection redisConnection = mock(RedisConnection.class);

        when(stringRedisTemplate.opsForGeo()).thenReturn(geoOps);
        when(stringRedisTemplate.opsForValue()).thenReturn(valueOps);
        when(stringRedisTemplate.opsForStream()).thenReturn(streamOps);
        when(stringRedisTemplate.getConnectionFactory()).thenReturn(redisConnectionFactory);
        when(redisConnectionFactory.getConnection()).thenReturn(redisConnection);
        when(redisConnection.ping()).thenReturn("PONG");

        for (RoleName rn : RoleName.values()) {
            if (roleRepository.findByName(rn.name()).isEmpty()) {
                RoleEntity role = new RoleEntity();
                role.setName(rn.name());
                role.setDescription(rn.name() + " role");
                roleRepository.save(role);
            }
        }
    }
}
