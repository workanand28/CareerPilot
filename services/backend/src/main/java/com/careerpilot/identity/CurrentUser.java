package com.careerpilot.identity;

import java.util.UUID;

/**
 * The signed-in person and their workspace. It comes from the verified Clerk token, never from something the
 * client sends. A controller gets it with {@code @AuthenticationPrincipal CurrentUser user}.
 */
public record CurrentUser(UUID id, UUID workspaceId, String role) {
}
