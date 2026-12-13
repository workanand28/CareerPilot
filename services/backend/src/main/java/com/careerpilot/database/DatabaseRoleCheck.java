package com.careerpilot.database;

import jakarta.annotation.PostConstruct;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Stops the application at startup when it is not signed in to the database as cp_app.
 * Any stronger role, such as "postgres", would skip row security and could show one user's data to another.
 */
@Component
class DatabaseRoleCheck {

    private static final String IS_SAFE = """
            SELECT rolname = 'cp_app' AND NOT rolsuper AND NOT rolbypassrls
                   AND NOT pg_has_role(rolname, 'cp_owner', 'MEMBER')
              FROM pg_roles WHERE rolname = current_user
            """;

    private final JdbcClient database;

    DatabaseRoleCheck(JdbcClient database) {
        this.database = database;
    }

    @PostConstruct
    void check() {
        if (!database.sql(IS_SAFE).query(Boolean.class).single()) {
            String role = database.sql("SELECT current_user").query(String.class).single();
            throw new IllegalStateException("The application must use the database role cp_app without extra rights, "
                    + "but it signed in as " + role + ". Check DB_APP_USER.");
        }
    }
}
