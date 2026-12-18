package com.careerpilot.database;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.careerpilot.BackendApplication;
import com.careerpilot.BackendTest;
import com.careerpilot.identity.CurrentUser;
import com.careerpilot.identity.IdentityService;
import com.careerpilot.identity.TenantTransaction;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import javax.xml.parsers.DocumentBuilderFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

/** The database that the migrations build, seen through the application's own connection. */
@BackendTest
class DatabaseTests {

    @Autowired
    private JdbcClient database;

    @Autowired
    private TenantTransaction tenant;

    @Autowired
    private IdentityService identities;

    @Test
    void theSixMigrationsCreateThe48TablesAndCpOwnerOwnsThem() throws SQLException {
        assertThat(inspect("careerpilot", "SELECT version FROM cp.flyway_schema_history WHERE success ORDER BY installed_rank"))
                .startsWith("1", "2", "3", "4", "5", "6");
        assertThat(inspect("careerpilot", """
                SELECT tablename FROM pg_tables WHERE schemaname = 'cp' AND tablename <> 'flyway_schema_history'"""))
                .hasSize(48);
        assertThat(inspect("careerpilot", """
                SELECT DISTINCT pg_get_userbyid(owner) FROM (
                  SELECT relowner AS owner FROM pg_class
                   WHERE relnamespace = 'cp'::regnamespace AND relname NOT LIKE 'flyway_schema_history%'
                  UNION SELECT proowner FROM pg_proc WHERE pronamespace = 'cp'::regnamespace
                  UNION SELECT nspowner FROM pg_namespace WHERE nspname = 'cp') o"""))
                .containsExactly("cp_owner");
    }

    /** "If the code and the amendment disagree, stop and decide which one is right. Then fix the other one." */
    @Test
    void theMigrationsAndTheSchemaDocumentBuildTheSameDatabase() throws Exception {
        try (Connection admin = TestDatabase.admin("postgres"); Statement statement = admin.createStatement()) {
            statement.execute("CREATE DATABASE from_document OWNER migration");
        }
        try (Connection admin = TestDatabase.admin("from_document"); Statement statement = admin.createStatement()) {
            statement.execute(DatabaseSetup.schema());
        }

        List<String> document = inspect("from_document", DatabaseDescription.SQL);
        assertThat(document).hasSizeGreaterThan(1000);
        assertThat(inspect("careerpilot", DatabaseDescription.SQL)).containsExactlyElementsOf(document);
    }

    /** So that the tests need no Docker, and test the same PostgreSQL as the schema tests. */
    @Test
    void theTestsUseTheSameEmbeddedPostgresAsTheSchemaTests() throws Exception {
        Map<String, String> schemaTests = embeddedPostgres(Path.of("../../docs/spec/sql/schema-check/pom.xml"));
        assertThat(schemaTests).containsKeys("embedded-postgres", "embedded-postgres-binaries-bom");
        assertThat(embeddedPostgres(Path.of("pom.xml"))).as("the parts and versions in docs/spec/sql/schema-check/pom.xml")
                .isEqualTo(schemaTests);
        assertThat(schemaTests.get("embedded-postgres-binaries-bom")).as("the version of the running test server")
                .startsWith(database.sql("SHOW server_version").query(String.class).single() + ".");
    }

    @Test
    void theApplicationIsSignedInAsCpApp() {
        assertThat(database.sql("SELECT session_user || ' ' || current_user").query(String.class).single())
                .isEqualTo("cp_app cp_app");
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "SET ROLE cp_owner",
        "SELECT * FROM cp.flyway_schema_history",
        "CREATE TABLE cp.mine (id int)",
        "ALTER TABLE cp.candidate_profiles DISABLE ROW LEVEL SECURITY",
        "SELECT * FROM cp.platform_admins"
    })
    void theApplicationCannotUseTheOwnersRights(String sql) {
        assertThatThrownBy(() -> database.sql(sql).update()).hasStackTraceContaining("ERROR: ")
                .rootCause().isInstanceOfSatisfying(SQLException.class, e -> assertThat(e.getSQLState()).isEqualTo("42501"));
    }

    @Test
    void aUserCannotReadOrChangeTheProfileOfAnotherUser() {
        CurrentUser anna = newUser("anna");
        CurrentUser ben = newUser("ben");
        tenant.run(anna, () -> database.sql("INSERT INTO cp.candidate_profiles (workspace_id, full_name) VALUES (?, 'Anna')")
                .param(anna.workspaceId()).update());

        String read = "SELECT full_name FROM cp.candidate_profiles";
        assertThat(tenant.run(anna, () -> database.sql(read).query(String.class).list())).containsExactly("Anna");
        assertThat(tenant.run(ben, () -> database.sql(read).query(String.class).list())).isEmpty();
        assertThat(database.sql(read).query(String.class).list()).as("without a user").isEmpty();
        assertThat(tenant.run(ben, () -> database.sql("UPDATE cp.candidate_profiles SET full_name = 'Ben'").update())).isZero();
        assertThatThrownBy(() -> tenant.run(ben, () -> database
                .sql("INSERT INTO cp.candidate_profiles (workspace_id, full_name) VALUES (?, 'Ben')")
                .param(anna.workspaceId()).update())).hasStackTraceContaining("row-level security");
    }

    @Test
    void theApplicationDoesNotStartWithAStrongerRole() {
        var wrongRole = new SpringApplicationBuilder(BackendApplication.class).web(WebApplicationType.SERVLET)
                .profiles("test").initializers(new TestDatabase());

        assertThatThrownBy(() -> wrongRole.run("--server.port=0",
                "--spring.datasource.username=migration", "--spring.datasource.password=only-for-tests"))
                .hasStackTraceContaining("it signed in as migration. Check DB_APP_USER.");
    }

    private CurrentUser newUser(String name) {
        return identities.findActive("test_" + name + "_" + UUID.randomUUID(), name + "@example.com").orElseThrow();
    }

    /** Each embedded PostgreSQL part in a Maven file, with its version, or "" when a BOM chooses it. */
    private static Map<String, String> embeddedPostgres(Path pom) throws Exception {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        NodeList dependencies = factory.newDocumentBuilder().parse(pom.toFile()).getElementsByTagName("dependency");
        Map<String, String> parts = new TreeMap<>();
        for (int i = 0; i < dependencies.getLength(); i++) {
            Element dependency = (Element) dependencies.item(i);
            if (child(dependency, "groupId").startsWith("io.zonky.test")) {
                parts.put(child(dependency, "artifactId"), child(dependency, "version"));
            }
        }
        return parts;
    }

    private static String child(Element parent, String name) {
        for (Node node = parent.getFirstChild(); node != null; node = node.getNextSibling()) {
            if (node.getNodeName().equals(name)) {
                return node.getTextContent().strip();
            }
        }
        return "";
    }

    /** Reads as the administrator of the temporary server, who sees everything. */
    private static List<String> inspect(String name, String sql) throws SQLException {
        List<String> lines = new ArrayList<>();
        try (Connection admin = TestDatabase.admin(name); Statement statement = admin.createStatement();
                ResultSet result = statement.executeQuery(sql)) {
            while (result.next()) {
                lines.add(result.getString(1));
            }
        }
        return lines;
    }
}
