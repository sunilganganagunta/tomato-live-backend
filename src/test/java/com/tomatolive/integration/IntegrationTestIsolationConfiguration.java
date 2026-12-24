package com.tomatolive.integration;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.boot.autoconfigure.flyway.FlywayDataSource;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.beans.factory.support.BeanDefinitionRegistry;
import org.springframework.beans.factory.support.BeanDefinitionRegistryPostProcessor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.config.TaskManagementConfigUtils;

import javax.sql.DataSource;

@TestConfiguration(proxyBeanMethods = false)
class IntegrationTestIsolationConfiguration {

    @Bean
    @Primary
    @FlywayDataSource
    DataSource integrationTestDataSource() {
        HikariConfig config = new HikariConfig();
        config.setJdbcUrl(RealInfrastructureIntegrationTestBase.postgresJdbcUrl());
        config.setUsername(RealInfrastructureIntegrationTestBase.postgresUsername());
        config.setPassword(RealInfrastructureIntegrationTestBase.postgresPassword());
        config.setDriverClassName("org.postgresql.Driver");
        config.setConnectionTimeout(2000);
        config.setMaximumPoolSize(5);
        config.setMinimumIdle(1);
        return new HikariDataSource(config);
    }

    @Bean
    @Primary
    RedisConnectionFactory integrationTestRedisConnectionFactory() {
        RedisStandaloneConfiguration config = new RedisStandaloneConfiguration(
                RealInfrastructureIntegrationTestBase.redisHost(),
                RealInfrastructureIntegrationTestBase.redisPort());
        config.setDatabase(RealInfrastructureIntegrationTestBase.REDIS_DATABASE);
        return new LettuceConnectionFactory(config);
    }

    @Bean
    @Primary
    RedisTemplate<Object, Object> redisTemplate(
            @Qualifier("integrationTestRedisConnectionFactory") RedisConnectionFactory connectionFactory) {
        RedisTemplate<Object, Object> template = new RedisTemplate<>();
        template.setConnectionFactory(connectionFactory);
        return template;
    }

    @Bean
    @Primary
    StringRedisTemplate integrationTestStringRedisTemplate(
            @Qualifier("integrationTestRedisConnectionFactory") RedisConnectionFactory connectionFactory) {
        return new StringRedisTemplate(connectionFactory);
    }

    @Bean
    static BeanDefinitionRegistryPostProcessor disableScheduledTaskRegistration() {
        return new BeanDefinitionRegistryPostProcessor() {
            @Override
            public void postProcessBeanDefinitionRegistry(BeanDefinitionRegistry registry) {
                // @EnableScheduling is unconditional, so remove its processor from this test-only context.
                String processorName = TaskManagementConfigUtils.SCHEDULED_ANNOTATION_PROCESSOR_BEAN_NAME;
                if (registry.containsBeanDefinition(processorName)) {
                    registry.removeBeanDefinition(processorName);
                }
            }

            @Override
            public void postProcessBeanFactory(ConfigurableListableBeanFactory beanFactory) {
            }
        };
    }
}
