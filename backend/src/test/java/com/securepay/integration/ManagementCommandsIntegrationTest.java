package com.securepay.integration;

import static org.junit.jupiter.api.Assertions.*;
import java.nio.file.Path;
import java.nio.charset.StandardCharsets;
import java.sql.DriverManager;
import java.io.ByteArrayInputStream;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.testcontainers.utility.MountableFile;
import com.securepay.service.ManagementCommands;
import com.securepay.config.DeploymentSecurityConfig;

class ManagementCommandsIntegrationTest extends AbstractIntegrationTest {
    @Test void bootstrapMigrationAndProvisioningUseDifferentPhysicalDatabaseAuthorities() throws Exception {
        String suffix=UUID.randomUUID().toString().replace("-","");
        String database="managed_"+suffix,migration="migrator_"+suffix,runtime="app_"+suffix;
        String migrationPassword=UUID.randomUUID().toString(),runtimePassword=UUID.randomUUID().toString();
        postgres.copyFileToContainer(MountableFile.forHostPath(Path.of("scripts/provision-database.sql").toAbsolutePath().toString()),"/tmp/provision.sql");
        var result=postgres.execInContainer("env","DB_NAME="+database,"DB_USERNAME="+runtime,"DB_MIGRATION_USERNAME="+migration,
                "DB_PASSWORD="+runtimePassword,"DB_MIGRATION_PASSWORD="+migrationPassword,
                "psql","-U",postgres.getUsername(),"-d","postgres","-f","/tmp/provision.sql");
        assertEquals(0,result.getExitCode(),"Disposable database bootstrap must succeed");
        Map<String,String> configuration=Map.of("DB_HOST",postgres.getHost(),"DB_PORT",postgres.getFirstMappedPort().toString(),
                "DB_NAME",database,"DB_USERNAME",runtime,"DB_MIGRATION_USERNAME",migration,"DB_MIGRATION_PASSWORD",migrationPassword);
        assertEquals(0,ManagementCommands.run("migrate",configuration,ByteArrayInputStream.nullInputStream()));
        String url=ManagementCommands.databaseUrl(configuration);
        try(var db=DriverManager.getConnection(url,runtime,runtimePassword)) {
            DeploymentSecurityConfig.validateRuntimeRole(db);
            try(var statement=db.createStatement();var rows=statement.executeQuery("SELECT mode FROM transfer_execution_control")) {
                assertTrue(rows.next());assertEquals("SYNCHRONOUS",rows.getString(1));
            }
        }
        String body="{\"firstName\":\"Ops\",\"lastName\":\"Test\",\"email\":\"ops@example.test\",\"password\":\"Isolated-only-password!\",\"reason\":\"Controlled disposable operator test\"}";
        assertEquals(0,ManagementCommands.run("provision-admin",configuration,new ByteArrayInputStream(body.getBytes(StandardCharsets.UTF_8))));
        try(var db=DriverManager.getConnection(url,migration,migrationPassword);var statement=db.createStatement();
                var rows=statement.executeQuery("SELECT a.database_role,u.role FROM administrator_provisioning_audit a JOIN users u ON a.user_id=u.id")) {
            assertTrue(rows.next());assertEquals(migration,rows.getString(1));assertEquals("ADMIN",rows.getString(2));
        }
        try(var db=DriverManager.getConnection(url,migration,migrationPassword);var grant=db.createStatement()) {
            grant.execute("GRANT UPDATE(enabled) ON fraud_policies TO \""+runtime+"\"");
        }
        try(var db=DriverManager.getConnection(url,runtime,runtimePassword)) {
            assertThrows(IllegalStateException.class,()->DeploymentSecurityConfig.validateRuntimeRole(db));
        }
        // Re-running migrations is safe and reapplies only the explicit runtime grant policy.
        assertEquals(0,ManagementCommands.run("migrate",configuration,ByteArrayInputStream.nullInputStream()));
        try(var db=DriverManager.getConnection(url,runtime,runtimePassword)) {
            DeploymentSecurityConfig.validateRuntimeRole(db);
        }

    }
}
