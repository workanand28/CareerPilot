import { auth } from "@clerk/nextjs/server";
import type { Metadata } from "next";
import { AccountCard } from "@/components/dashboard/account-card";

export const metadata: Metadata = { title: "Overview" };

export default async function OverviewPage() {
  await auth.protect();

  return (
    <>
      <h1 className="text-2xl font-semibold tracking-tight">Overview</h1>
      <AccountCard />
      <section className="mt-6 rounded-xl border border-dashed p-8">
        <h2 className="font-medium">Nothing here yet</h2>
        <p className="mt-1 max-w-prose text-muted-foreground">
          Your matches, applications and tasks will appear here. The first step, uploading your resume, is not ready yet.
        </p>
      </section>
    </>
  );
}
