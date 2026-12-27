\set ON_ERROR_STOP on
-- Separate risk database and accounts on the same server. Fails if they already exist.
\getenv app_password RISK_APP_PASSWORD
\getenv migrator_password RISK_MIGRATOR_PASSWORD
CREATE ROLE securepay_risk_app LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION NOBYPASSRLS PASSWORD :'app_password';
CREATE ROLE securepay_risk_migrator LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION NOBYPASSRLS PASSWORD :'migrator_password';
CREATE DATABASE securepay_risk OWNER securepay_risk_migrator;
REVOKE ALL ON DATABASE securepay_risk FROM PUBLIC;
GRANT CONNECT ON DATABASE securepay_risk TO securepay_risk_app;
\connect securepay_risk
REVOKE CREATE ON SCHEMA public FROM PUBLIC;
