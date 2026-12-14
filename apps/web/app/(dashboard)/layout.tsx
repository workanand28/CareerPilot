import { UserButton } from "@clerk/nextjs";
import { AppSidebar } from "@/components/dashboard/app-sidebar";
import { SidebarInset, SidebarProvider, SidebarTrigger } from "@/components/ui/sidebar";

// eslint-disable-next-line @clerk/next/require-auth-protection -- It shows no user data. A layout does not run again for each page, so every page checks by itself.
export default function DashboardLayout({ children }: LayoutProps<"/">) {
  return (
    <SidebarProvider>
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
