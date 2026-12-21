-- First-volume bootstrap only. psql quotes secret values as SQL literals.
\set app_password `cat /run/secrets/risk_app_password`
\set migrator_password `cat /run/secrets/risk_migrator_password`
CREATE ROLE securepay_risk_app LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION NOBYPASSRLS PASSWORD :'app_password';
CREATE ROLE securepay_risk_migrator LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION NOBYPASSRLS PASSWORD :'migrator_password';
ALTER DATABASE securepay_risk OWNER TO securepay_risk_migrator;
REVOKE ALL ON DATABASE securepay_risk FROM PUBLIC;
GRANT CONNECT ON DATABASE securepay_risk TO securepay_risk_app;
REVOKE CREATE ON SCHEMA public FROM PUBLIC;
