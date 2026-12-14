"use client";

import {
  BriefcaseBusinessIcon,
  ChartNoAxesColumnIcon,
  FileTextIcon,
  LayoutDashboardIcon,
  ListChecksIcon,
  SettingsIcon,
  type LucideIcon,
} from "lucide-react";
import Link from "next/link";
import { usePathname } from "next/navigation";
import { Logo } from "@/components/logo";
import {
  Sidebar,
  SidebarContent,
  SidebarGroup,
  SidebarHeader,
  SidebarMenu,
  SidebarMenuBadge,
  SidebarMenuButton,
  SidebarMenuItem,
  useSidebar,
} from "@/components/ui/sidebar";

/** A page without an address is not built yet. Add the address together with the page. */
const pages: { title: string; icon: LucideIcon; href?: string }[] = [
  { title: "Overview", icon: LayoutDashboardIcon, href: "/overview" },
  { title: "Jobs", icon: BriefcaseBusinessIcon },
  { title: "Resumes", icon: FileTextIcon },
  { title: "Applications", icon: ListChecksIcon },
  { title: "Analytics", icon: ChartNoAxesColumnIcon },
  { title: "Settings", icon: SettingsIcon },
];

export function AppSidebar() {
  const pathname = usePathname();
  const { setOpenMobile } = useSidebar();

  return (
    <Sidebar>
      <SidebarHeader className="h-14 justify-center px-4">
        <Logo />
      </SidebarHeader>
      <SidebarContent>
        <SidebarGroup>
          <nav aria-label="Dashboard">
            <SidebarMenu className="gap-1">
              {pages.map(({ title, icon: Icon, href }) => {
                const active = href !== undefined && (pathname === href || pathname.startsWith(`${href}/`));
                return (
                  <SidebarMenuItem key={title}>
                    {href ? (
                      <SidebarMenuButton
                        isActive={active}
                        render={
                          <Link
                            href={href}
                            aria-current={active ? "page" : undefined}
                            onClick={() => setOpenMobile(false)}
                          />
                        }
                      >
                        <Icon aria-hidden="true" />
                        <span>{title}</span>
                      </SidebarMenuButton>
                    ) : (
                      <>
                        <SidebarMenuButton disabled>
                          <Icon aria-hidden="true" />
                          <span>{title}</span>
                        </SidebarMenuButton>
                        <SidebarMenuBadge className="text-muted-foreground">Soon</SidebarMenuBadge>
                      </>
                    )}
                  </SidebarMenuItem>
                );
              })}
            </SidebarMenu>
          </nav>
        </SidebarGroup>
      </SidebarContent>
    </Sidebar>
  );
}
