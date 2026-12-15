package com.careerpilot.identity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.careerpilot.BackendTest;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

/** The helper that every service uses to reach a user's data. */
@BackendTest
class TenantTransactionTests {

    private static final String WHO = """
            SELECT concat_ws(' ', current_setting('app.workspace_id', true), current_setting('app.user_id', true))""";

    @Autowired
    private TenantTransaction tenant;

    @Autowired
    private IdentityService identities;

    @Autowired
    private TransactionTemplate ordinaryTransaction;

    @Autowired
    private JdbcClient database;

    @Test
    void theDatabaseKnowsTheUserOnlyInsideTheTransaction() {
        CurrentUser anna = newUser("anna");

        assertThat(tenant.run(anna, this::who)).isEqualTo(anna.workspaceId() + " " + anna.id());
        // More calls than the pool has connections, so one of them uses the same connection again.
        for (int i = 0; i < 20; i++) {
            assertThat(who()).isBlank();
        }
    }

    @Test
    void anErrorUndoesTheWork() {
        CurrentUser anna = newUser("anna");

        assertThatThrownBy(() -> tenant.run(anna, () -> {
            rename(anna, "Changed");
            throw new IllegalArgumentException("stop");
        })).hasMessage("stop");

        assertThat(nameOfWorkspace(anna)).isEqualTo("Personal workspace");
        assertThat(who()).isBlank();
    }

    @Test
    void successSavesTheWork() {
        CurrentUser anna = newUser("anna");

        tenant.run(anna, () -> rename(anna, "Changed"));

        assertThat(nameOfWorkspace(anna)).isEqualTo("Changed");
    }

    @Test
    void itNeverChangesTheUserInsideAnOpenTransaction() {
        CurrentUser anna = newUser("anna");
        CurrentUser ben = newUser("ben");

        assertThatThrownBy(() -> tenant.run(anna, () -> tenant.run(ben, this::who)))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("already open");
        assertThatThrownBy(() -> ordinaryTransaction.execute(status -> tenant.run(anna, this::who)))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("already open");
    }

    /** The "wrong user" test. */
    @Test
    void oneUserCannotChangeTheWorkspaceOfAnother() {
        CurrentUser anna = newUser("anna");
        CurrentUser ben = newUser("ben");

        assertThat(tenant.run(ben, () -> rename(anna, "Ben was here"))).isZero();
        assertThat(rename(anna, "Nobody was here")).as("without the helper").isZero();
        assertThat(nameOfWorkspace(anna)).isEqualTo("Personal workspace");
    }

    private String who() {
        return database.sql(WHO).query(String.class).single();
    }

    private int rename(CurrentUser owner, String name) {
        return database.sql("UPDATE cp.workspaces SET name = ? WHERE id = ?").params(name, owner.workspaceId()).update();
    }

    private String nameOfWorkspace(CurrentUser owner) {
        return tenant.run(owner, () -> database.sql("SELECT name FROM cp.workspaces WHERE id = ?")
                .param(owner.workspaceId()).query(String.class).single());
    }

    private CurrentUser newUser(String name) {
        return identities.findActive("user_" + name + "_" + UUID.randomUUID(), name + "@example.com").orElseThrow();
    }
}
