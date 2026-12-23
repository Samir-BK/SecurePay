package com.securepay.config;

import javax.sql.DataSource;
import java.sql.Connection;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.context.annotation.Profile;
import org.springframework.boot.sql.init.dependency.DependsOnDatabaseInitialization;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

@Configuration(proxyBeanMethods = false)
@Profile({"deployment", "container-local"})
public class DeploymentSecurityConfig {
    @Bean
    @DependsOnDatabaseInitialization
    InitializingBean deploymentSecurityGuard(Environment environment, AuthSessionProperties sessions, DataSource dataSource,
            org.springframework.boot.kafka.autoconfigure.KafkaProperties kafka) {
        return () -> {
            boolean local = java.util.Arrays.asList(environment.getActiveProfiles()).contains("container-local");
            if (local) validateContainerSettings(environment, sessions);
            else validateSettings(environment, sessions);
            if (!local && environment.getProperty("securepay.kafka.enabled",Boolean.class,false)) {
                validateKafkaProperties(kafka.buildProducerProperties());
                validateKafkaProperties(kafka.buildConsumerProperties());
                validateKafkaProperties(kafka.buildAdminProperties());
            }
            try (Connection db = dataSource.getConnection()) { if (!local) validateDatabaseTls(db); validateRuntimeRole(db); }
        };
    }
    public static void validateContainerSettings(Environment env, AuthSessionProperties sessions) {
        if (env.getProperty("spring.flyway.enabled",Boolean.class,true)
                || env.getProperty("DB_MIGRATION_PASSWORD") != null || env.getProperty("DB_MIGRATION_PASSWORD_FILE") != null
                || java.util.Arrays.asList(env.getActiveProfiles()).contains("deployment")
                || sessions.origins().stream().anyMatch(origin -> !java.util.Set.of("localhost","127.0.0.1","[::1]").contains(java.net.URI.create(origin).getHost()))) fail();
    }
    public static void validateSettings(Environment env, AuthSessionProperties sessions) {
        if (env.getProperty("spring.flyway.enabled",Boolean.class,true) || !sessions.secureCookie()
                || sessions.origins().stream().anyMatch(origin -> !origin.startsWith("https://"))
                || !"verify-full".equals(env.getProperty("DB_SSLMODE"))
                || env.getProperty("DB_SSL_ROOT_CERT","").isBlank()) fail();
        if (!env.getProperty("server.ssl.enabled",Boolean.class,false)
                && !java.util.Set.of("127.0.0.1","::1").contains(env.getProperty("server.address",""))) fail();
        for (String secret : new String[]{"DB_PASSWORD","JWT_SECRET"}) {
            String value = env.getProperty(secret,"");
            if (value.isBlank() || value.startsWith("replace_") || value.contains("change_me")) fail();
        }
        if (env.getProperty("DB_MIGRATION_PASSWORD") != null || env.getProperty("DB_MIGRATION_PASSWORD_FILE") != null) fail();
        if (env.getProperty("securepay.kafka.enabled",Boolean.class,false)) {
            if (!"SASL_SSL".equals(env.getProperty("spring.kafka.security.protocol"))
                    || !java.util.Set.of("SCRAM-SHA-256","SCRAM-SHA-512").contains(env.getProperty("KAFKA_SASL_MECHANISM","SCRAM-SHA-512"))
                    || env.getProperty("KAFKA_SASL_JAAS_CONFIG","").isBlank()
                    || env.getProperty("KAFKA_SSL_TRUSTSTORE_LOCATION","").isBlank()
                    || env.getProperty("KAFKA_SSL_TRUSTSTORE_PASSWORD","").isBlank()) fail();
        }
    }
    public static void validateDatabaseTls(Connection db) throws Exception {
        String query = java.net.URI.create(db.getMetaData().getURL().substring(5)).getRawQuery();
        var modes = query == null ? java.util.List.<String>of() : java.util.Arrays.stream(query.split("&"))
                .map(part -> java.net.URLDecoder.decode(part,java.nio.charset.StandardCharsets.UTF_8))
                .filter(part -> part.startsWith("sslmode=")).toList();
        if (!modes.equals(java.util.List.of("sslmode=verify-full"))) fail();
        try (var statement=db.createStatement();var rows=statement.executeQuery("SELECT ssl FROM pg_stat_ssl WHERE pid=pg_backend_pid()")) {
            if (!rows.next() || !rows.getBoolean(1)) fail();
        }
    }
    public static void validateKafkaProperties(java.util.Map<String,Object> properties) {
        if (!"SASL_SSL".equals(properties.get("security.protocol"))
                || !"https".equals(properties.get("ssl.endpoint.identification.algorithm"))
                || !java.util.Set.of("SCRAM-SHA-256","SCRAM-SHA-512").contains(String.valueOf(properties.get("sasl.mechanism")))) fail();
        for (String key : new String[]{"sasl.jaas.config","ssl.truststore.location","ssl.truststore.password"}) {
            Object value=properties.get(key);
            String secret=value instanceof org.apache.kafka.common.config.types.Password password ? password.value() : value instanceof String text ? text : "";
            if (secret.isBlank()) fail();
        }
    }
    public static void validateRuntimeRole(Connection db) throws Exception {
        String sql="""
            SELECT r.rolsuper OR r.rolcreatedb OR r.rolcreaterole OR r.rolreplication OR r.rolbypassrls
                OR EXISTS(SELECT 1 FROM pg_auth_members WHERE member=r.oid)
                OR has_schema_privilege(current_user,'public','CREATE')
                OR EXISTS(SELECT 1 FROM pg_class c JOIN pg_namespace n ON n.oid=c.relnamespace
                    WHERE n.nspname='public' AND pg_has_role(current_user,c.relowner,'MEMBER'))
                OR EXISTS(SELECT 1 FROM pg_class c JOIN pg_namespace n ON n.oid=c.relnamespace
                    WHERE n.nspname='public' AND c.relkind IN ('r','p','v','m','f')
                    AND has_table_privilege(current_user,c.oid,'TRIGGER,TRUNCATE,DELETE'))
                OR has_table_privilege(current_user,'administrator_provisioning_audit','SELECT,INSERT,UPDATE')
                OR has_table_privilege(current_user,'audit_logs','UPDATE')
                OR has_column_privilege(current_user,'users','role','UPDATE')
                OR has_table_privilege(current_user,'transfer_execution_control','UPDATE')
                OR has_column_privilege(current_user,'transfer_execution_control','mode','UPDATE')
                OR has_column_privilege(current_user,'fraud_policies','enabled','UPDATE')
                OR has_column_privilege(current_user,'fraud_policies','approved_at','UPDATE')
                OR has_column_privilege(current_user,'fraud_policies','revoked_at','UPDATE')
            FROM pg_roles r WHERE r.rolname=current_user
            """;
        try (var statement = db.createStatement(); var rows = statement.executeQuery(sql)) {
            if (!rows.next() || rows.getBoolean(1)) fail();
        }
    }
    private static void fail() { throw new IllegalStateException("Deployment security requirements not satisfied; check the deployment guide"); }
}
