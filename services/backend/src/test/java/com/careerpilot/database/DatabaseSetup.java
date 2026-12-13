package com.careerpilot.database;

import java.io.IOException;
import java.io.StringReader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import org.postgresql.PGConnection;

/**
 * Prepares a new database, once. It runs PART 0 of the schema (the roles and the empty schema "cp"),
 * gives cp_app and cp_system strong passwords, and saves those passwords in ".env".
 * Flyway creates the tables later, when the backend starts.
 *
 * <p>Run it in services/backend: {@code mvn -q test-compile exec:exec@database-setup}
 *
 * <p>It lives in the test folder so that it is never part of the packaged application.
 */
public final class DatabaseSetup {

    static final Path SCHEMA = Path.of("../../docs/spec/sql/v1.1_reference_schema.sql");
    private static final String START_OF_PART_1 = "\nSET ROLE cp_owner;\n";

    /** Role name, and the start of its two names in ".env". */
    private static final Map<String, String> LOGIN_ROLES = Map.of("cp_app", "DB_APP", "cp_system", "DB_SYSTEM");

    private static final String LETTERS = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789";

    private DatabaseSetup() {
    }

    public static void main(String[] args) throws Exception {
        try {
            setUp(Path.of(".env"));
        } catch (SetupException | SQLException e) {
            System.err.println("\nThe database is not ready. " + e.getMessage());
            System.exit(1);
        }
        System.out.println("""

                The database is ready. Start the backend to create the tables: mvn spring-boot:run
                Now copy the passwords from ".env" to your password manager. They are stored nowhere else.""");
    }

    static void setUp(Path envFile) throws IOException, SQLException {
        Properties env = read(envFile);
        String url = env.getProperty("DB_URL", "").strip();
        String migrationUser = env.getProperty("DB_MIGRATION_USER", "").strip();
        checkSettings(url, migrationUser, env.getProperty("DB_MIGRATION_PASSWORD", ""));

        try (Connection db = DriverManager.getConnection(url, migrationUser, env.getProperty("DB_MIGRATION_PASSWORD"))) {
            int version = db.getMetaData().getDatabaseMajorVersion();
            if (version != 17) {
                throw new SetupException("The schema needs PostgreSQL 17, but this is version " + version + ".");
            }
            // Passwords are saved before they are set, so a crash in between cannot lose them.
            addMissingNamesAndPasswords(db, envFile, env, migrationUser);

            try (Statement statement = db.createStatement()) {
                statement.execute(part0());
            }
            System.out.println("Created the roles and the schema \"cp\".");

            for (String role : LOGIN_ROLES.keySet()) {
                // The driver sends only a hash, so the password cannot end up in a server log.
                db.unwrap(PGConnection.class).alterUserPassword(role, password(env, role).toCharArray(), "scram-sha-256");
            }
        }
        for (String role : LOGIN_ROLES.keySet()) {
            String user = env.getProperty(LOGIN_ROLES.get(role) + "_USER");
            try (Connection db = DriverManager.getConnection(url, user, password(env, role))) {
                System.out.println("Signed in as " + one(db, "SELECT current_user") + ".");
            }
        }
    }

    private static void checkSettings(String url, String user, String password) {
        if (url.isEmpty() || user.isEmpty() || password.isBlank() || (url + user).contains("YOUR-")) {
            throw new SetupException("Fill in DB_URL, DB_MIGRATION_USER and DB_MIGRATION_PASSWORD in \".env\" first.");
        }
        if (!url.startsWith("jdbc:postgresql://") || url.contains("@") || url.contains("password=")) {
            throw new SetupException("DB_URL must look like the one in \".env.example\", without a user or a password.");
        }
        if (url.contains(":6543")) {
            throw new SetupException("Use the session pooler on port 5432. Migrations are not safe on port 6543.");
        }
        if (!url.startsWith("jdbc:postgresql://localhost:") && !url.contains("sslmode=")) {
            throw new SetupException("Add ?sslmode=require to DB_URL, so that the connection is encrypted.");
        }
    }

    private static void addMissingNamesAndPasswords(Connection db, Path envFile, Properties env, String migrationUser)
            throws IOException, SQLException {
        // Through the Supabase pooler every name ends with the project: "postgres.abc" and "cp_app.abc".
        String project = migrationUser.contains(".") ? migrationUser.substring(migrationUser.indexOf('.')) : "";
        for (String role : LOGIN_ROLES.keySet()) {
            String name = LOGIN_ROLES.get(role);
            if (password(env, role).isBlank()) {
                if (one(db, "SELECT 1 FROM pg_roles WHERE rolname = '" + role + "'") != null) {
                    throw new SetupException("This database already has the role " + role + ", so somebody set its password "
                            + "before. Copy it from the password manager to " + name + "_PASSWORD in \".env\".");
                }
                env.setProperty(name + "_PASSWORD", newPassword());
            }
            env.setProperty(name + "_USER", role + project);
        }
        List<String> lines = new ArrayList<>(Files.readAllLines(envFile));
        for (String name : LOGIN_ROLES.values()) {
            for (String key : List.of(name + "_USER", name + "_PASSWORD")) {
                String line = key + "=" + env.getProperty(key);
                int old = lines.stream().map(l -> l.split("=", 2)[0].strip()).toList().indexOf(key);
                if (old >= 0) {
                    lines.set(old, line);
                } else {
                    lines.add(line);
                }
            }
        }
        Files.write(envFile, lines);
    }

    private static Properties read(Path envFile) throws IOException {
        if (!Files.exists(envFile)) {
            throw new SetupException("Copy \".env.example\" to \".env\" and fill it in first.");
        }
        Properties env = new Properties();
        env.load(new StringReader(Files.readString(envFile)));
        return env;
    }

    static String schema() throws IOException {
        return Files.readString(SCHEMA).replace("\r\n", "\n");
    }

    private static String part0() throws IOException {
        String schema = schema();
        return schema.substring(0, schema.indexOf(START_OF_PART_1));
    }

    private static String password(Properties env, String role) {
        return env.getProperty(LOGIN_ROLES.get(role) + "_PASSWORD", "");
    }

    private static String newPassword() {
        StringBuilder password = new StringBuilder();
        new SecureRandom().ints(40, 0, LETTERS.length()).forEach(i -> password.append(LETTERS.charAt(i)));
        return password.toString();
    }

    private static String one(Connection db, String sql) throws SQLException {
        try (Statement statement = db.createStatement(); ResultSet result = statement.executeQuery(sql)) {
            return result.next() ? result.getString(1) : null;
        }
    }

    /** The user can fix this. The message says how. */
    static class SetupException extends RuntimeException {
        SetupException(String message) {
            super(message);
        }
    }
}
