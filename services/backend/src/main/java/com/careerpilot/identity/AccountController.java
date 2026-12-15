package com.careerpilot.identity;

import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** The signed-in user and their workspace (v1.0 blueprint, section 8.2). */
@RestController
@RequestMapping("/api/v1")
class AccountController {

    private final TenantTransaction tenant;
    private final JdbcClient database;

    AccountController(TenantTransaction tenant, JdbcClient database) {
        this.tenant = tenant;
        this.database = database;
    }

    @GetMapping("/me")
    Me me(@AuthenticationPrincipal CurrentUser user) {
        return tenant.run(user, () -> database.sql("SELECT id, email FROM cp.users WHERE id = ?")
                .param(user.id()).query(Me.class).single());
    }

    @GetMapping("/workspaces/current")
    Workspace currentWorkspace(@AuthenticationPrincipal CurrentUser user) {
        return tenant.run(user, () -> database.sql("""
                        SELECT w.id, w.name, w.timezone, p.code, p.name AS plan_name
                          FROM cp.workspaces w JOIN cp.plans p ON p.code = w.plan_code
                         WHERE w.id = ?""")
                .param(user.workspaceId())
                .query((row, number) -> new Workspace(row.getObject("id", UUID.class), row.getString("name"),
                        row.getString("timezone"), user.role(),
                        new Plan(row.getString("code"), row.getString("plan_name"))))
                .single());
    }

    record Me(UUID id, String email) {
    }

    record Workspace(UUID id, String name, String timezone, String role, Plan plan) {
    }

    record Plan(String code, String name) {
    }
}
