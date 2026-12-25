\set ON_ERROR_STOP on
-- Run as a cluster administrator on the postgres maintenance database, never on development data.
-- Names and secrets are read from the operator environment, not command-line password arguments.
\getenv runtime_role DB_USERNAME
\getenv migration_role DB_MIGRATION_USERNAME
\getenv database_name DB_NAME
\getenv runtime_password DB_PASSWORD
\getenv migration_password DB_MIGRATION_PASSWORD
-- CREATE (not ALTER/IF NOT EXISTS) deliberately fails if roles/database already exist.
CREATE ROLE :"migration_role" LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION NOBYPASSRLS PASSWORD :'migration_password';
CREATE ROLE :"runtime_role" LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION NOBYPASSRLS PASSWORD :'runtime_password';
CREATE DATABASE :"database_name" OWNER :"migration_role";
REVOKE ALL ON DATABASE :"database_name" FROM PUBLIC;
GRANT CONNECT ON DATABASE :"database_name" TO :"runtime_role";
-- Existing databases need a reviewed maintenance/ownership-transfer plan, never a volume reset.
