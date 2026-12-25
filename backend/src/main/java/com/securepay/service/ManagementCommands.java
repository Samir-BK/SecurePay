package com.securepay.service;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import jakarta.validation.Validation;
import org.flywaydb.core.Flyway;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.json.JsonMapper;
import com.securepay.config.SecretFiles;
import com.securepay.dto.request.RegisterRequest;

/** Explicit offline commands: no HTTP server, background workers or runtime JWT configuration. */
public final class ManagementCommands {
    private ManagementCommands() {}
    public static int run(String command, Map<String,String> environment, InputStream input) {
        try {
            String url = databaseUrl(environment);
            String migration = required(environment, "DB_MIGRATION_USERNAME");
            String runtime = required(environment, "DB_USERNAME");
            if (!runtime.matches("[a-z][a-z0-9_]{2,62}") || runtime.equals(migration) || runtime.equals("public"))
                throw new IllegalArgumentException();
            String password = SecretFiles.resolve("DB_MIGRATION_PASSWORD", environment::get);
            if (password == null || password.isBlank() || password.startsWith("replace_")) throw new IllegalArgumentException();
            if (command.equals("migrate")) {
                Flyway.configure().dataSource(url, migration, password).locations("classpath:db/migration").load().migrate();
                try (Connection db = DriverManager.getConnection(url, migration, password)) { applyRuntimeGrants(db, runtime); }
                System.out.println("Migrations and runtime grants applied");
            } else if (command.equals("provision-admin")) {
                byte[] bytes = input.readNBytes(16385);
                if (bytes.length > 16384) throw new IllegalArgumentException();
                var json = JsonMapper.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build();
                var node = json.readTree(bytes);
                for (String field : new String[]{"firstName","lastName","email","password","reason"})
                    if (!node.has(field) || !node.get(field).isString()) throw new IllegalArgumentException();
                var request = new RegisterRequest(node.get("firstName").asText().strip(),node.get("lastName").asText().strip(),
                        node.get("email").asText().strip().toLowerCase(Locale.ROOT),node.get("password").asText());
                try (var validation = Validation.buildDefaultValidatorFactory()) {
                    if (!validation.getValidator().validate(request).isEmpty()) throw new IllegalArgumentException();
                }
                AuthService.validatePassword(request.password());
                String reason = node.get("reason").asText().strip();
                if (reason.length() < 12 || reason.length() > 500) throw new IllegalArgumentException();
                try (Connection db = DriverManager.getConnection(url, migration, password)) {
                    provision(db, request, reason);
                }
                System.out.println("Administrator created; provisioning audit recorded");
            } else throw new IllegalArgumentException();
            return 0;
        } catch (Exception failure) {
            // JDBC, parser and validation exceptions can contain credentials. Never print their text/cause.
            System.err.println("Management command failed; verify input, authority and configuration (details withheld)");
            return 1;
        }
    }
    public static String databaseUrl(Map<String,String> env) {
        String host = required(env,"DB_HOST"), port = required(env,"DB_PORT"), name = required(env,"DB_NAME");
        String ssl = env.getOrDefault("DB_SSLMODE","disable");
        if (!host.matches("[A-Za-z0-9.-]+") || !port.matches("[0-9]{1,5}") || !name.matches("[A-Za-z0-9_]+")
                || !java.util.Set.of("disable","verify-full").contains(ssl)) throw new IllegalArgumentException();
        String root = env.getOrDefault("DB_SSL_ROOT_CERT", "");
        if ((ssl.equals("disable") && !java.util.Set.of("localhost","127.0.0.1").contains(host))
                || (ssl.equals("verify-full") && root.isBlank())) throw new IllegalArgumentException();
        return "jdbc:postgresql://"+host+":"+port+"/"+name+"?sslmode="+ssl
                + (root.isBlank() ? "" : "&sslrootcert="+java.net.URLEncoder.encode(root,StandardCharsets.UTF_8));
    }
    public static void applyRuntimeGrants(Connection db, String runtime) throws Exception {
        if (!runtime.matches("[a-z][a-z0-9_]{2,62}") || runtime.equals("public")) throw new IllegalArgumentException();
        try (var resource = ManagementCommands.class.getResourceAsStream("/db/operations/runtime-grants.sql")) {
            if (resource == null) throw new IllegalStateException();
            String sql = new String(resource.readAllBytes(),StandardCharsets.UTF_8).replace("${runtime}","\""+runtime+"\"");
            db.setAutoCommit(false);
            try (var statement = db.createStatement()) { statement.execute(sql); db.commit(); }
            catch (Exception failure) { db.rollback(); throw failure; }
        }
    }
    public static void provision(Connection db, RegisterRequest request, String reason) throws Exception {
        db.setAutoCommit(false);
        try {
            try (var setting = db.prepareStatement("SELECT set_config('securepay.provisioning_reason',?,true)")) {
                setting.setString(1,reason); setting.execute();
            }
            try (var insert = db.prepareStatement("INSERT INTO users(id,first_name,last_name,email,password_hash,role) VALUES (?,?,?,?,?,'ADMIN')")) {
                insert.setObject(1, UUID.randomUUID()); insert.setString(2,request.firstName()); insert.setString(3,request.lastName());
                insert.setString(4,request.email()); insert.setString(5,new BCryptPasswordEncoder(12).encode(request.password())); insert.executeUpdate();
            }
            db.commit();
        } catch (Exception failure) { db.rollback(); throw failure; }
    }
    private static String required(Map<String,String> env,String key) {
        String value = env.get(key);
        if (value == null || value.isBlank()) throw new IllegalArgumentException();
        return value;
    }
}
