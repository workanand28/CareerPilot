package com.careerpilot.database;

import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import java.io.IOException;
import java.io.StringReader;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Properties;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.PropertiesPropertySource;

/**
 * A temporary PostgreSQL 17 for the tests and for {@link com.careerpilot.LocalBackend}. All tests share it.
 *
 * <p>It copies the Supabase rules that matter: the migration user is not a superuser, and every role except
 * the administrator of this temporary server must send the right password. {@link DatabaseSetup} prepares it,
 * in the same way as a real database.
 */
public final class TestDatabase implements ApplicationContextInitializer<ConfigurableApplicationContext> {

    private static final String SIGN_IN_RULES = """
            host all postgres 127.0.0.1/32 trust
            host all postgres ::1/128      trust
            host all all      127.0.0.1/32 scram-sha-256
            host all all      ::1/128      scram-sha-256
            """;

    private static EmbeddedPostgres server;
    private static Properties settings;

    @Override
    public void initialize(ConfigurableApplicationContext context) {
        // First, so that a real database in ".env" is never used by mistake.
        context.getEnvironment().getPropertySources()
                .addFirst(new PropertiesPropertySource("temporaryDatabase", settings()));
    }

    /** The same names as in ".env". */
    static synchronized Properties settings() {
        if (settings == null) {
            try {
                server = EmbeddedPostgres.builder().start();
                try (Connection admin = admin("postgres"); Statement statement = admin.createStatement()) {
                    try (ResultSet file = statement.executeQuery("SHOW hba_file")) {
                        file.next();
                        Files.writeString(Path.of(file.getString(1)), SIGN_IN_RULES);
                    }
                    statement.execute("SELECT pg_reload_conf()");
                    statement.execute("CREATE ROLE migration LOGIN CREATEROLE CREATEDB BYPASSRLS PASSWORD 'only-for-tests'");
                }
                settings = newDatabase("careerpilot");
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            } catch (SQLException e) {
                throw new IllegalStateException("The temporary database did not start", e);
            }
        }
        return settings;
    }

    /** The first database creates the roles. Roles belong to the whole server, so a later one reuses them. */
    private static Properties newDatabase(String name) throws IOException, SQLException {
        try (Connection admin = admin("postgres"); Statement statement = admin.createStatement()) {
            statement.execute("CREATE DATABASE " + name + " OWNER migration");
        }
        Path env = Files.createTempFile("careerpilot", ".env");
        try {
            Files.writeString(env, """
                    # A comment that must stay
                    DB_URL=jdbc:postgresql://localhost:%d/%s
                    DB_MIGRATION_USER=migration
                    DB_MIGRATION_PASSWORD=only-for-tests
                    DB_APP_PASSWORD=
                    """.formatted(server.getPort(), name));
            DatabaseSetup.setUp(env);
            Properties result = new Properties();
            result.load(new StringReader(Files.readString(env)));
            return result;
        } finally {
            Files.delete(env);
        }
    }

    /** The administrator of the temporary server. Supabase does not give anybody this much power. */
    public static Connection admin(String database) throws SQLException {
        return DriverManager.getConnection(
                "jdbc:postgresql://localhost:" + server.getPort() + "/" + database, "postgres", "unused");
    }
}
