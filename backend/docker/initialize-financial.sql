\set ON_ERROR_STOP on
-- First-volume initialization only. Reuse the reviewed role/database bootstrap.
\setenv DB_PASSWORD `cat /run/secrets/financial_runtime_password`
\setenv DB_MIGRATION_PASSWORD `cat /run/secrets/financial_migration_password`
\i /opt/securepay/provision-database.sql
