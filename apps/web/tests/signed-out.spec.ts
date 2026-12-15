import { expect, test } from "@playwright/test";

/** Add every new dashboard page here. */
const dashboardPages = ["/overview"];

for (const path of dashboardPages) {
  test(`a signed-out visitor cannot open ${path}`, async ({ page }) => {
    await page.goto(path);

    await expect(page).toHaveURL(/\/sign-in/);
    // The form comes from Clerk's server, which can take longer than the usual 5 seconds.
    await expect(page.getByRole("heading", { name: /sign in/i })).toBeVisible({ timeout: 30_000 });
    await expect(page.getByRole("navigation", { name: "Dashboard" })).toHaveCount(0);
  });

  test(`${path} sends nothing from the dashboard to a signed-out visitor`, async ({ request }) => {
    const response = await request.get(path, { maxRedirects: 0 });

    expect(response.status()).toBe(307);
    expect(await response.text()).not.toContain("Overview");
  });
}

test("a signed-out visitor can open the landing page", async ({ page }) => {
  await page.goto("/");

  await expect(page).toHaveURL("/");
  await expect(page.getByRole("link", { name: "Sign in" })).toBeVisible();
  await expect(page.getByRole("link", { name: "Create your account" })).toBeVisible();
  await expect(page.getByRole("link", { name: "Open your dashboard" })).toHaveCount(0);
});
