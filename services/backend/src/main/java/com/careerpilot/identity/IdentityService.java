package com.careerpilot.identity;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import java.time.Duration;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/** Finds the user and the workspace that belong to a Clerk account, and creates them at the first sign-in. */
@Service
public class IdentityService {

    private static final String ACTIVE = "ACTIVE";

    private final JdbcClient database;
    private final TenantTransaction tenant;

    /**
     * Every request needs this answer. It may be this old, so a suspended or deleted account can work a little
     * longer, which is less than the 60 seconds that a Clerk token lives.
     */
    private final Cache<SignIn, CurrentUser> activeUsers =
            Caffeine.newBuilder().expireAfterWrite(Duration.ofSeconds(30)).maximumSize(10_000).build();

    IdentityService(JdbcClient database, TenantTransaction tenant) {
        this.database = database;
        this.tenant = tenant;
    }

    /**
     * Empty when the user or the workspace is not active.
     *
     * @param email from the verified token. Null is fine for a user we already know
     */
    public Optional<CurrentUser> findActive(String clerkUserId, String email) {
        SignIn signIn = new SignIn(clerkUserId, email);
        CurrentUser known = activeUsers.getIfPresent(signIn);
        if (known != null) {
            return Optional.of(known);
        }
        Optional<CurrentUser> found = load(signIn);
        found.ifPresent(user -> activeUsers.put(signIn, user));
        return found;
    }

    private Optional<CurrentUser> load(SignIn signIn) {
        Identity identity = lookUp(signIn)
                .filter(found -> found.workspaceId() != null || !found.isActive())
                .orElseGet(() -> create(signIn));
        if (!identity.isActive()) {
            return Optional.empty();
        }
        CurrentUser user = new CurrentUser(identity.userId(), identity.workspaceId(), identity.role());
        Account account = tenant.run(user, () -> readAccount(user));
        if (!account.workspaceStatus().equals(ACTIVE)) {
            return Optional.empty();
        }
        if (signIn.email() != null && !signIn.email().equals(account.email())) {
            // The user changed the address in Clerk. For a known user this only saves the new one.
            create(signIn);
        }
        return Optional.of(user);
    }

    private Optional<Identity> lookUp(SignIn signIn) {
        // One row for each workspace, the user's own one first.
        return database.sql("SELECT user_id, workspace_id, member_role AS role, user_status FROM cp.lookup_identity(?)")
                .param(signIn.clerkUserId()).query(Identity.class).list().stream().findFirst();
    }

    private Identity create(SignIn signIn) {
        // Clerk sends a name it does not know back as text, such as "{{user.mail}}".
        if (signIn.email() == null || !signIn.email().contains("@")) {
            throw new IllegalStateException("The Clerk token has no valid claim \"email\". "
                    + "Add it in the Clerk dashboard, as the README explains.");
        }
        return database.sql("SELECT user_id, workspace_id, member_role AS role, user_status FROM cp.bootstrap_identity(?, ?)")
                .params(signIn.clerkUserId(), signIn.email()).query(Identity.class).single();
    }

    private Account readAccount(CurrentUser user) {
        return database.sql("""
                        SELECT u.email, w.status AS workspace_status FROM cp.users u, cp.workspaces w
                         WHERE u.id = ? AND w.id = ?""")
                .params(user.id(), user.workspaceId()).query(Account.class).single();
    }

    private record SignIn(String clerkUserId, String email) {
    }

    private record Identity(UUID userId, UUID workspaceId, String role, String userStatus) {

        boolean isActive() {
            return userStatus.equals(ACTIVE);
        }
    }

    private record Account(String email, String workspaceStatus) {
    }
}
