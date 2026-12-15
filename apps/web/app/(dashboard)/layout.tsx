import { UserButton } from "@clerk/nextjs";
import { cookies } from "next/headers";
import { Suspense } from "react";
import { AppSidebar } from "@/components/dashboard/app-sidebar";
import { SidebarInset, SidebarProvider, SidebarTrigger } from "@/components/ui/sidebar";

// eslint-disable-next-line @clerk/next/require-auth-protection -- It shows no user data. A layout does not run again for each page, so every page checks by itself.
export default function DashboardLayout({ children }: LayoutProps<"/">) {
  return (
    <Suspense>
      <DashboardFrame>{children}</DashboardFrame>
    </Suspense>
  );
}

async function DashboardFrame({ children }: { children: React.ReactNode }) {
  // components/ui/sidebar.tsx saves this cookie when someone opens or closes the menu.
  const menuOpen = (await cookies()).get("sidebar_state")?.value !== "false";

  return (
    <SidebarProvider defaultOpen={menuOpen}>
      <AppSidebar />
      <SidebarInset>
        <header className="flex h-14 items-center justify-between border-b px-4">
          <SidebarTrigger />
          <UserButton />
        </header>
        <div className="w-full max-w-5xl flex-1 p-5 sm:p-8">{children}</div>
      </SidebarInset>
    </SidebarProvider>
  );
}
