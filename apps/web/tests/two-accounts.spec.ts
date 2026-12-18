import { clerk } from "@clerk/testing/playwright";
import { expect, test, type APIRequestContext, type Browser, type Page } from "@playwright/test";
import { anna, ben } from "./test-users";

/**
 * The Week 1 check (plan.md, Day 7): two accounts try to open each other's data.
 *
 * The website never takes an id from the address, so this test also asks the backend directly: with the real Clerk
 * token of one user, and the ids of the other user in every place a request can carry them.
 */

const backend = "http://localhost:8080/api/v1";

type Account = { email: string; userId: string; workspaceId: string; page: Page };

/** Signs in in a new browser window, as on another computer, and reads the account from the backend. */
async function signIn(browser: Browser, baseURL: string, request: APIRequestContext, email: string): Promise<Account> {
  const page = await (await browser.newContext({ baseURL })).newPage();
  // Clerk's helper needs a page that is open to everyone.
  await page.goto("/");
  await clerk.signIn({ page, emailAddress: email });

  const me = await (await ask(request, page, "GET", "/me")).json();
  const workspace = await (await ask(request, page, "GET", "/workspaces/current")).json();
  expect(me.email).toBe(email);
  return { email, userId: me.id, workspaceId: workspace.id, page };
}

/**
 * Asks the backend with the token that the website would send. Clerk renews the token every minute, so it is read
 * before each request. The request carries no cookies of the browser.
 */
async function ask(request: APIRequestContext, page: Page, method: string, path: string,
  headers: Record<string, string> = {}) {
  // After a new page, Clerk needs a moment in the browser before it has the session.
  await clerk.loaded({ page });
  const token = await page.evaluate(() => window.Clerk.session?.getToken());
  expect(token, "Clerk gave no token").toBeTruthy();
  return request.fetch(`${backend}${path}`, { method, headers: { ...headers, Authorization: `Bearer ${token}` } });
}

/** Every way the viewer could try to name the owner's data. */
function attempts(owner: Account) {
  const ids = `userId=${owner.userId}&user_id=${owner.userId}&workspaceId=${owner.workspaceId}`
    + `&workspace_id=${owner.workspaceId}&id=${owner.workspaceId}`;
  const headers = { "X-User-Id": owner.userId, "X-Workspace-Id": owner.workspaceId };
  return [
    { method: "GET", path: "/me", headers },
    { method: "GET", path: "/workspaces/current", headers },
    { method: "GET", path: `/me?${ids}` },
    { method: "GET", path: `/workspaces/current?${ids}` },
    { method: "GET", path: `/users/${owner.userId}` },
    { method: "GET", path: `/workspaces/${owner.workspaceId}` },
    { method: "GET", path: `/workspaces/${owner.workspaceId}/members` },
    { method: "PUT", path: `/workspaces/${owner.workspaceId}` },
    { method: "PATCH", path: "/workspaces/current", headers },
    { method: "DELETE", path: `/workspaces/${owner.workspaceId}` },
    { method: "DELETE", path: `/users/${owner.userId}` },
  ];
}

test("one account cannot open or change the other account's data", async ({ browser, baseURL, request }) => {
  const annasAccount = await signIn(browser, baseURL!, request, anna);
  const bensAccount = await signIn(browser, baseURL!, request, ben);
  expect(annasAccount.userId).not.toBe(bensAccount.userId);
  expect(annasAccount.workspaceId).not.toBe(bensAccount.workspaceId);

  for (const [viewer, owner] of [[annasAccount, bensAccount], [bensAccount, annasAccount]]) {
    const before = await ask(request, owner.page, "GET", "/workspaces/current").then((answer) => answer.text());
    // The owner sees their own data, so the checks below look for something that is really there.
    expect(before).toContain(owner.workspaceId);

    for (const { method, path, headers } of attempts(owner)) {
      const answer = await ask(request, viewer.page, method, path, headers);
      const body = await answer.text();
      const attempt = `${viewer.email}: ${method} ${path} ${JSON.stringify(headers ?? {})}`;
      for (const ownersData of [owner.email, owner.userId, owner.workspaceId]) {
        expect(body, `${attempt} answered ${answer.status()} with the other account's data`).not.toContain(ownersData);
      }
      // A request that works may only show the viewer's own data.
      if (answer.ok()) expect(body, attempt).toMatch(new RegExp(`${viewer.userId}|${viewer.workspaceId}`));
    }

    // The website, with the owner's ids in the address.
    await viewer.page.goto(`/overview?userId=${owner.userId}&workspaceId=${owner.workspaceId}`);
    await expect(viewer.page.getByRole("region", { name: "Your account" })).toContainText(viewer.email, { timeout: 30_000 });
    // The page's code repeats its address, so only the text on the page is checked for the ids.
    expect(await viewer.page.content()).not.toContain(owner.email);
    const text = await viewer.page.locator("body").innerText();
    for (const ownersData of [owner.email, owner.userId, owner.workspaceId]) expect(text).not.toContain(ownersData);

    // Nothing of the owner changed.
    const after = await ask(request, owner.page, "GET", "/workspaces/current").then((answer) => answer.text());
    expect(after).toBe(before);
  }

  for (const { page } of [annasAccount, bensAccount]) await page.context().close();
});
