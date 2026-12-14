import { defineConfig, devices } from "@playwright/test";

export default defineConfig({
  testDir: "./tests",
  forbidOnly: !!process.env.CI,
  use: {
    baseURL: "http://localhost:3000",
    // Uses the Microsoft Edge that Windows already has, so there is no extra browser to download.
    ...devices["Desktop Edge"],
    channel: "msedge",
  },
  webServer: {
    command: "npm run dev",
    url: "http://localhost:3000",
    reuseExistingServer: !process.env.CI,
    timeout: 120_000,
  },
});
