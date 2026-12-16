import { createClerkClient } from "@clerk/backend";
import { clerkSetup } from "@clerk/testing/playwright";
import { expect, test as setup } from "@playwright/test";
import { anna, ben } from "./test-users";

setup("prepare Clerk and the two test users", async () => {
  const secretKey = process.env.CLERK_SECRET_KEY ?? "";
  expect(secretKey.startsWith("sk_test_"), "CLERK_SECRET_KEY must be a development key (sk_test_...)").toBe(true);
  await clerkSetup();

  const { users } = createClerkClient({ secretKey });
  for (const email of [anna, ben]) {
    const { totalCount } = await users.getUserList({ emailAddress: [email] });
    if (totalCount === 0) await users.createUser({ emailAddress: [email], skipPasswordRequirement: true });
  }
});
