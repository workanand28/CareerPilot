import { clerk } from "@clerk/testing/playwright";
import { expect, test, type Page } from "@playwright/test";
import { anna, ben } from "./test-users";

async function openDashboardAs(page: Page, email: string) {
  // Clerk's helper needs a page that is open to everyone.
  await page.goto("/");
  await clerk.signIn({ page, emailAddress: email });
  await page.goto("/overview");
}

const account = (page: Page) => page.getByRole("region", { name: "Your account" });

test("the dashboard shows the email and the plan from the backend", async ({ page }) => {
  await openDashboardAs(page, anna);

  await expect(account(page)).toContainText(anna, { timeout: 30_000 });
  await expect(account(page)).toContainText("PlanFree");
});

/** The "wrong user" test: nothing of the first user may stay behind, in the browser or on the server. */
test("the next user of the same browser sees only their own account", async ({ page }) => {
  await openDashboardAs(page, anna);
  await expect(account(page)).toContainText(anna, { timeout: 30_000 });
  await page.goto("/");
  await clerk.signOut({ page });
  await page.goto("/overview");
  await expect(page).toHaveURL(/\/sign-in/);

  await openDashboardAs(page, ben);

  await expect(account(page)).toContainText(ben, { timeout: 30_000 });
  expect(await page.content()).not.toContain(anna);
});

test("the side menu stays closed after a reload", async ({ page }) => {
  await openDashboardAs(page, anna);
  const overview = page.getByRole("navigation", { name: "Dashboard" }).getByRole("link", { name: "Overview" });
  await expect(overview).toBeInViewport();

  await page.getByRole("button", { name: "Toggle Sidebar" }).first().click();
  await expect(overview).not.toBeInViewport();
  await page.reload();

  await expect(page.getByRole("heading", { name: "Overview" })).toBeVisible({ timeout: 30_000 });
  await expect(overview).not.toBeInViewport();
});
