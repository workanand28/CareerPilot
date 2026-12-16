import "server-only";
import { auth } from "@clerk/nextjs/server";

/** The answers of the backend. They must match AccountController.java. */
type Me = { id: string; email: string };
type Workspace = {
  id: string;
  name: string;
  timezone: string;
  role: "OWNER" | "MEMBER";
  plan: { code: string; name: string };
};

export const getMe = () => get<Me>("/me");
export const getWorkspace = () => get<Workspace>("/workspaces/current");

/** Asks the backend as the signed-in user. The backend finds the user and the workspace from the token alone. */
async function get<T>(path: string): Promise<T> {
  const backendUrl = process.env.BACKEND_URL;
  if (!backendUrl) throw new Error("BACKEND_URL is missing. Add it to .env.local, as in .env.example.");

  const { getToken } = await auth.protect();
  const response = await fetch(`${backendUrl}/api/v1${path}`, {
    headers: { Authorization: `Bearer ${await getToken()}` },
    signal: AbortSignal.timeout(10_000),
  });
  if (!response.ok) {
    // For our own log. Next.js does not send this text to the browser on the live website.
    const { code, traceId } = await response.json().catch(() => ({}));
    throw new Error(`The backend answered ${response.status} ${code} to GET ${path} (trace id ${traceId})`);
  }
  return response.json();
}
