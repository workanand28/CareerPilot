-- Flyway runs this before each migration, so cp_owner owns everything that the migrations create.
-- "afterConnect" does not work for this: Flyway switches back to the sign-in user before each migration.
SET ROLE cp_owner;
