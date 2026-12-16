"use client";

import { useEffect } from "react";
import { Button } from "@/components/ui/button";

export default function DashboardError({ error, retry }: { error: unknown; retry: () => void }) {
  useEffect(() => {
    console.error(error);
  }, [error]);

  return (
    <div role="alert">
      <h1 className="text-2xl font-semibold tracking-tight">We could not load this page</h1>
      <p className="mt-2 max-w-prose text-muted-foreground">
        Wait a moment and try again. If it still does not work, sign out and sign in again.
      </p>
      <Button className="mt-6" onClick={() => retry()}>
        Try again
      </Button>
    </div>
  );
}
