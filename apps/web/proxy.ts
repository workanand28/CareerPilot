import { clerkMiddleware } from "@clerk/nextjs/server";

/** Anyone can open these pages, and every page below them. All other addresses need sign-in. */
const publicPages = ["/sign-in", "/sign-up"];

/**
 * Sends signed-out visitors to the sign-in page before anything is shown.
 * Do not rely on this alone: every dashboard page must also call `auth.protect()`.
 */
export default clerkMiddleware(async (auth, request) => {
  const { pathname } = request.nextUrl;
  const isPublic = pathname === "/" || publicPages.some((page) => pathname === page || pathname.startsWith(`${page}/`));
  if (isPublic) return;

  const { isAuthenticated, redirectToSignIn } = await auth();
  if (!isAuthenticated) return redirectToSignIn();
});

export const config = {
  matcher: [
    // Skip Next.js's own files and all static files.
    "/((?!_next|[^?]*\\.(?:html?|css|js(?!on)|jpe?g|webp|png|gif|svg|ttf|woff2?|ico|csv|docx?|xlsx?|zip|webmanifest)).*)",
    "/(api|trpc)(.*)",
  ],
};
