package com.careerpilot.identity;

import java.util.function.Supplier;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The only way to work with a user's data (section 3 of the amendment). It opens a transaction and tells the
 * database whose data it may show. Use it instead of {@code @Transactional}: without it, the tables with user
 * data return no rows.
 */
@Component
public class TenantTransaction {

    /** "true" ends the setting with the transaction, so the next user of this connection does not get it. */
    private static final String SET_USER =
            "SELECT set_config('app.workspace_id', ?, true), set_config('app.user_id', ?, true)";

    private final TransactionTemplate transaction;
    private final JdbcClient database;

    TenantTransaction(PlatformTransactionManager transactions, JdbcClient database) {
        this.transaction = new TransactionTemplate(transactions);
        this.database = database;
    }

    /** Saves everything when the work succeeds, and nothing when it throws an exception. */
    public <T> T run(CurrentUser user, Supplier<T> work) {
        // Joining an open transaction would change the user in the middle of somebody else's work.
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("A transaction is already open. Start TenantTransaction once, at the outside.");
        }
        return transaction.execute(status -> {
            database.sql(SET_USER).params(user.workspaceId().toString(), user.id().toString()).query().singleRow();
            return work.get();
        });
    }
}
