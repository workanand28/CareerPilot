package com.careerpilot.database;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.careerpilot.database.DatabaseSetup.SetupException;
import java.io.IOException;
import java.io.StringReader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.Properties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** The program that prepares a new database. {@link TestDatabase} has already used it once. */
class DatabaseSetupTests {

    @TempDir
    private Path folder;
    private Path env;

    @BeforeEach
    void chooseTheFile() {
        env = folder.resolve(".env");
    }

    @Test
    void itGivesEachRoleItsOwnStrongPassword() throws SQLException {
        Properties settings = TestDatabase.settings();
        String app = settings.getProperty("DB_APP_PASSWORD");
        String system = settings.getProperty("DB_SYSTEM_PASSWORD");

        assertThat(app).matches("[A-Za-z0-9]{40}").isNotEqualTo(system);
        assertThat(system).matches("[A-Za-z0-9]{40}");
        assertThatThrownBy(() -> DriverManager.getConnection(settings.getProperty("DB_URL"), "cp_app", "wrong"))
                .isInstanceOf(SQLException.class).hasMessageContaining("password authentication failed");
    }

    @Test
    void runningItAgainKeepsThePasswordsAndTheOtherLines() throws Exception {
        Properties settings = TestDatabase.settings();
        write(settings.getProperty("DB_URL"), "migration", "DB_APP_PASSWORD=" + settings.getProperty("DB_APP_PASSWORD"),
                "# my comment", "DB_SYSTEM_PASSWORD=" + settings.getProperty("DB_SYSTEM_PASSWORD"), "CLERK_ISSUER=https://a.example");

        DatabaseSetup.setUp(env);

        assertThat(Files.readAllLines(env)).contains("# my comment", "CLERK_ISSUER=https://a.example");
        assertThat(read()).containsEntry("DB_APP_USER", "cp_app").containsEntry("DB_SYSTEM_USER", "cp_system")
                .containsEntry("DB_APP_PASSWORD", settings.getProperty("DB_APP_PASSWORD"))
                .containsEntry("DB_SYSTEM_PASSWORD", settings.getProperty("DB_SYSTEM_PASSWORD"));
    }

    @Test
    void itNeverReplacesAPasswordThatSomebodyElseMayUse() throws Exception {
        Properties settings = TestDatabase.settings();
        write(settings.getProperty("DB_URL"), "migration");
        String before = Files.readString(env);

        assertThatThrownBy(() -> DatabaseSetup.setUp(env)).isInstanceOf(SetupException.class)
                .hasMessageContaining("already has the role").hasMessageContaining("password manager");

        assertThat(Files.readString(env)).isEqualTo(before);
        try (Connection db = DriverManager.getConnection(
                settings.getProperty("DB_URL"), "cp_app", settings.getProperty("DB_APP_PASSWORD"))) {
            assertThat(db.isValid(5)).isTrue();
        }
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "jdbc:postgresql://YOUR-POOLER-HOST:5432/postgres?sslmode=require | Fill in DB_URL",
        "postgresql://postgres.abc:secret@db.invalid:5432/postgres        | must look like",
        "jdbc:postgresql://db.invalid:5432/postgres?password=secret       | must look like",
        "jdbc:postgresql://db.invalid:6543/postgres?sslmode=require       | port 5432",
        "jdbc:postgresql://db.invalid:5432/postgres                       | sslmode=require"
    })
    void itExplainsAWrongAddress(String url, String explanation) throws IOException {
        write(url, "postgres.abc");

        assertThatThrownBy(() -> DatabaseSetup.setUp(env)).isInstanceOf(SetupException.class)
                .hasMessageContaining(explanation).message().doesNotContain("secret");
    }

    @Test
    void itExplainsAMissingFile() {
        assertThatThrownBy(() -> DatabaseSetup.setUp(env)).isInstanceOf(SetupException.class).hasMessageContaining(".env.example");
    }

    private void write(String url, String user, String... more) throws IOException {
        Files.writeString(env, "DB_URL=" + url + "\nDB_MIGRATION_USER=" + user
                + "\nDB_MIGRATION_PASSWORD=only-for-tests\n" + String.join("\n", more) + "\n");
    }

    private Properties read() throws IOException {
        Properties result = new Properties();
        result.load(new StringReader(Files.readString(env)));
        return result;
    }
}
