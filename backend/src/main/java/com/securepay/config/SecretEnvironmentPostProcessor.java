package com.securepay.config;

import java.util.HashMap;
import org.springframework.boot.EnvironmentPostProcessor;
import org.springframework.boot.SpringApplication;
import org.springframework.core.Ordered;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;

public class SecretEnvironmentPostProcessor implements EnvironmentPostProcessor, Ordered {
    @Override public int getOrder() { return Ordered.LOWEST_PRECEDENCE; }
    @Override public void postProcessEnvironment(ConfigurableEnvironment environment, SpringApplication application) {
        // Reject deployment migration authority before datasource/Flyway auto-configuration can run.
        if (java.util.Arrays.stream(environment.getActiveProfiles()).anyMatch(profile -> profile.equals("deployment") || profile.equals("container-local"))
                && (environment.getProperty("spring.flyway.enabled",Boolean.class,true)
                    || environment.getProperty("DB_MIGRATION_PASSWORD") != null
                    || environment.getProperty("DB_MIGRATION_PASSWORD_FILE") != null))
            throw new IllegalStateException("Deployment runtime must not run migrations or receive migration credentials");
        var secrets = new HashMap<String,Object>();
        for (String key : new String[]{"DB_PASSWORD","DB_MIGRATION_PASSWORD","JWT_SECRET",
                "KAFKA_SASL_JAAS_CONFIG","KAFKA_SSL_TRUSTSTORE_PASSWORD","SERVER_SSL_KEY_STORE_PASSWORD"}) {
            String value = SecretFiles.resolve(key, environment::getProperty);
            if (value != null && !value.isBlank()) secrets.put(key, value);
        }
        environment.getPropertySources().addFirst(new MapPropertySource("securepay-file-secrets", secrets));
    }
}
