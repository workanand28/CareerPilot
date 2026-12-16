import { existsSync } from "node:fs";
import { defineConfig, devices } from "@playwright/test";

// The Clerk keys, for the tests with a signed-in user. Next.js reads this file by itself.
if (existsSync(".env.local")) process.loadEnvFile(".env.local");

// Uses the Microsoft Edge that Windows already has, so there is no extra browser to download.
const edge = { ...devices["Desktop Edge"], channel: "msedge" };

export default defineConfig({
  testDir: "./tests",
  forbidOnly: !!process.env.CI,
  // For one whole test. It must be longer than the longest wait inside a test.
  timeout: 90_000,
  use: { baseURL: "http://localhost:3000" },
  projects: [
    { name: "setup", testMatch: "global.setup.ts" },
    { name: "edge", use: edge, dependencies: ["setup"] },
  ],
  // The tests always start both servers themselves. A backend that already runs may use a real database, and
  // the tests would save their users there.
  webServer: [
    {
      command: "mvn -q spring-boot:test-run@local",
      cwd: "../../services/backend",
      url: "http://localhost:8080/actuator/health",
      reuseExistingServer: false,
      timeout: 300_000,
    },
    {
      command: "npm run dev",
      url: "http://localhost:3000",
      env: { BACKEND_URL: "http://localhost:8080" },
      reuseExistingServer: false,
      timeout: 120_000,
    },
  ],
});
