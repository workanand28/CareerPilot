import { getMe, getWorkspace } from "@/lib/backend";

export async function AccountCard() {
  const [me, workspace] = await Promise.all([getMe(), getWorkspace()]);

  return (
    <section aria-labelledby="account" className="mt-6 rounded-xl border p-6">
      <h2 id="account" className="font-medium">
        Your account
      </h2>
      <dl className="mt-4 grid gap-4 sm:grid-cols-2">
        <div>
          <dt className="text-sm text-muted-foreground">Email</dt>
          <dd className="mt-1 wrap-anywhere">{me.email}</dd>
        </div>
        <div>
          <dt className="text-sm text-muted-foreground">Plan</dt>
          <dd className="mt-1">{workspace.plan.name}</dd>
        </div>
      </dl>
    </section>
  );
}
