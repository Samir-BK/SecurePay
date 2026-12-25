package com.securepay.config;

import static org.junit.jupiter.api.Assertions.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.boot.SpringApplication;

class SecretConfigurationTest {
    @TempDir Path temp;
    @Test void filesLoadWithoutLeakingTheirValueInFailureMessages() throws Exception {
        Path secret=temp.resolve("password");Files.writeString(secret,"isolated-test-value\n");
        var env=new MockEnvironment().withProperty("DB_PASSWORD_FILE",secret.toString());
        new SecretEnvironmentPostProcessor().postProcessEnvironment(env,new SpringApplication());
        assertEquals("isolated-test-value",env.getProperty("DB_PASSWORD"));
        env.withProperty("DB_PASSWORD","other");
        var failure=assertThrows(IllegalArgumentException.class,()->SecretFiles.resolve("DB_PASSWORD",env::getProperty));
        assertFalse(failure.toString().contains("isolated-test-value"));
        assertFalse(failure.toString().contains(secret.toString()));
    }
    @Test void rejectsMissingLargeEmptyAndSymlinkSecretFiles() throws Exception {
        for(String text:new String[]{"", "x".repeat(16385)}) {
            Path p=temp.resolve("secret");Files.writeString(p,text);
            assertThrows(IllegalArgumentException.class,()->SecretFiles.resolve("JWT_SECRET",Map.of("JWT_SECRET_FILE",p.toString())::get));
        }
        Path link=temp.resolve("link");Files.createSymbolicLink(link,temp.resolve("secret"));
        assertThrows(IllegalArgumentException.class,()->SecretFiles.resolve("JWT_SECRET",Map.of("JWT_SECRET_FILE",link.toString())::get));
    }
    private MockEnvironment deployment() {
        return new MockEnvironment().withProperty("spring.flyway.enabled","false").withProperty("DB_SSLMODE","verify-full")
            .withProperty("DB_SSL_ROOT_CERT","/explicit/ca.pem").withProperty("DB_PASSWORD","test-value")
            .withProperty("JWT_SECRET","test-value").withProperty("server.address","127.0.0.1");
    }
    private AuthSessionProperties sessions() { return new AuthSessionProperties(Duration.ofDays(7),Duration.ofDays(1),true,"https://securepay.example"); }
    @Test void deploymentRejectsMigrationCredentialsPlaintextDbAndPublicHttpBind() {
        assertDoesNotThrow(()->DeploymentSecurityConfig.validateSettings(deployment(),sessions()));
        for(var change:Map.of("spring.flyway.enabled","true","DB_SSLMODE","disable","DB_MIGRATION_PASSWORD","not-for-runtime","server.address","0.0.0.0").entrySet()) {
            var env=deployment().withProperty(change.getKey(),change.getValue());
            assertThrows(IllegalStateException.class,()->DeploymentSecurityConfig.validateSettings(env,sessions()));
        }
    }
    @Test void kafkaDeploymentRequiresAuthenticatedVerifiedTlsWithoutEnablingAdmission() {
        var env=deployment().withProperty("securepay.kafka.enabled","true");
        assertThrows(IllegalStateException.class,()->DeploymentSecurityConfig.validateSettings(env,sessions()));
        env.withProperty("spring.kafka.security.protocol","SASL_SSL").withProperty("KAFKA_SASL_JAAS_CONFIG","test-secret")
            .withProperty("KAFKA_SSL_TRUSTSTORE_LOCATION","/explicit/truststore").withProperty("KAFKA_SSL_TRUSTSTORE_PASSWORD","test-secret");
        assertDoesNotThrow(()->DeploymentSecurityConfig.validateSettings(env,sessions()));
    }
    @Test void sensitiveDtosHaveRedactedStringRepresentations() {
        assertEquals("LoginRequest[redacted]",new com.securepay.dto.request.LoginRequest("hidden@example.test","hidden-password").toString());
        assertEquals("RegisterRequest[redacted]",new com.securepay.dto.request.RegisterRequest("A","B","hidden@example.test","hidden-password").toString());
        assertEquals("AuthResponse[redacted]",new com.securepay.dto.response.AuthResponse("hidden-token","Bearer",300,null).toString());
    }
    @Test void secretFilesPreserveSignificantWhitespaceAndRejectInvalidUtf8() throws Exception {
        Path secret=temp.resolve("exact");Files.writeString(secret," leading and trailing \n");
        assertEquals(" leading and trailing ",SecretFiles.resolve("DB_PASSWORD",Map.of("DB_PASSWORD_FILE",secret.toString())::get));
        Files.write(secret,new byte[]{(byte)0xC3,(byte)0x28});
        assertThrows(IllegalArgumentException.class,()->SecretFiles.resolve("DB_PASSWORD",Map.of("DB_PASSWORD_FILE",secret.toString())::get));
    }

    @Test void effectiveKafkaClientOverridesCannotDisableTransportVerification() {
        var properties=new java.util.HashMap<String,Object>(Map.of("security.protocol","SASL_SSL",
            "ssl.endpoint.identification.algorithm","https","sasl.mechanism","SCRAM-SHA-512",
            "sasl.jaas.config","test-only","ssl.truststore.location","/explicit/truststore","ssl.truststore.password","test-only"));
        assertDoesNotThrow(()->DeploymentSecurityConfig.validateKafkaProperties(properties));
        properties.put("security.protocol","PLAINTEXT");
        assertThrows(IllegalStateException.class,()->DeploymentSecurityConfig.validateKafkaProperties(properties));
        properties.put("security.protocol","SASL_SSL");properties.put("ssl.endpoint.identification.algorithm","");
        assertThrows(IllegalStateException.class,()->DeploymentSecurityConfig.validateKafkaProperties(properties));
    }
    @Test void actualDatabaseUrlCannotOverrideTheRequiredVerificationMode() throws Exception {
        var db=org.mockito.Mockito.mock(java.sql.Connection.class);
        var metadata=org.mockito.Mockito.mock(java.sql.DatabaseMetaData.class);
        org.mockito.Mockito.when(db.getMetaData()).thenReturn(metadata);
        org.mockito.Mockito.when(metadata.getURL()).thenReturn("jdbc:postgresql://localhost/test?sslmode=disable");
        assertThrows(IllegalStateException.class,()->DeploymentSecurityConfig.validateDatabaseTls(db));
        org.mockito.Mockito.when(metadata.getURL()).thenReturn("jdbc:postgresql://localhost/test?sslmode=verify-full&sslmode=disable");
        assertThrows(IllegalStateException.class,()->DeploymentSecurityConfig.validateDatabaseTls(db));
        org.mockito.Mockito.when(metadata.getURL()).thenReturn("jdbc:postgresql://localhost/test?sslmode=verify-full&ssl%6dode=require");
        assertThrows(IllegalStateException.class,()->DeploymentSecurityConfig.validateDatabaseTls(db));
    }

    @Test void emptyAndExampleEnvironmentSecretsFailBeforeConnecting() {
        for (String value : new String[]{"", "replace_with_local_password", "change_me"})
            assertThrows(IllegalArgumentException.class,()->SecretFiles.resolve("DB_PASSWORD",Map.of("DB_PASSWORD",value)::get));
    }

    @Test void deploymentRejectsMigrationAuthorityBeforeLoadingSecretsOrStartingDatabaseWork() {
        var env=new MockEnvironment().withProperty("spring.flyway.enabled","true");env.setActiveProfiles("deployment");
        var processor=new SecretEnvironmentPostProcessor();
        assertThrows(IllegalStateException.class,()->processor.postProcessEnvironment(env,new SpringApplication()));
        env.withProperty("spring.flyway.enabled","false").withProperty("DB_MIGRATION_PASSWORD_FILE","/must-not-be-read");
        assertThrows(IllegalStateException.class,()->processor.postProcessEnvironment(env,new SpringApplication()));
    }

    @Test void offlineCommandsRequireExplicitVerifiedTlsForRemoteDatabases() {
        var env=new java.util.HashMap<String,String>(Map.of("DB_HOST","database.example","DB_PORT","5432","DB_NAME","securepay"));
        assertThrows(IllegalArgumentException.class,()->com.securepay.service.ManagementCommands.databaseUrl(env));
        env.put("DB_SSLMODE","verify-full");
        assertThrows(IllegalArgumentException.class,()->com.securepay.service.ManagementCommands.databaseUrl(env));
        env.put("DB_SSL_ROOT_CERT","/explicit/database-ca.pem");
        assertTrue(com.securepay.service.ManagementCommands.databaseUrl(env).contains("sslmode=verify-full"));
    }

    @Test void containerLocalRetainsOfflineMigrationAndLoopbackOnlyBoundaries() {
        var env=new MockEnvironment().withProperty("spring.flyway.enabled","false");env.setActiveProfiles("container-local");
        var local=new AuthSessionProperties(Duration.ofDays(7),Duration.ofDays(1),false,"http://localhost:8081");
        assertDoesNotThrow(()->DeploymentSecurityConfig.validateContainerSettings(env,local));
        assertThrows(IllegalStateException.class,()->DeploymentSecurityConfig.validateContainerSettings(env,sessions()));
        env.withProperty("DB_MIGRATION_PASSWORD_FILE","/must-not-be-mounted");
        assertThrows(IllegalStateException.class,()->DeploymentSecurityConfig.validateContainerSettings(env,local));
        assertThrows(IllegalStateException.class,()->new SecretEnvironmentPostProcessor().postProcessEnvironment(env,new SpringApplication()));
    }
    @Test void containerLocalCannotOverrideTheDeploymentProfile() {
        var env=new MockEnvironment().withProperty("spring.flyway.enabled","false");env.setActiveProfiles("deployment","container-local");
        var local=new AuthSessionProperties(Duration.ofDays(7),Duration.ofDays(1),false,"http://localhost:8081");
        assertThrows(IllegalStateException.class,()->DeploymentSecurityConfig.validateContainerSettings(env,local));
    }

}
