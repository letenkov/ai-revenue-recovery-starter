-- Run once on an empty volume. Flyway owns the schema in each database.
\getenv app_user DB_USER
\getenv app_password DB_PASSWORD
\getenv app_db DB_NAME
CREATE ROLE :"app_user" LOGIN PASSWORD :'app_password';
CREATE DATABASE :"app_db" OWNER :"app_user";
CREATE DATABASE recovery_test OWNER :"app_user";
