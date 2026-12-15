-- Empty local cluster only. Flyway owns the schema in each database.
\getenv app_user DB_USER
\getenv app_password DB_PASSWORD
\getenv app_db DB_NAME
\getenv migrator_password MIGRATOR_PASSWORD
\getenv admin_password POSTGRES_PASSWORD
SELECT :'app_password' = :'migrator_password' OR :'migrator_password' = :'admin_password' OR :'app_password' = :'admin_password' AS same_password \gset
\if :same_password
  DO $$ BEGIN RAISE EXCEPTION 'Use distinct local passwords'; END $$;
\endif
CREATE ROLE rr_migrator LOGIN PASSWORD :'migrator_password';
CREATE ROLE rr_runtime NOLOGIN;
CREATE ROLE :"app_user" LOGIN PASSWORD :'app_password' IN ROLE rr_runtime;
CREATE DATABASE :"app_db" OWNER rr_migrator;
CREATE DATABASE recovery_test OWNER rr_migrator;
