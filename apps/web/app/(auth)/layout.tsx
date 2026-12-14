import { Logo } from "@/components/logo";

export default function AuthLayout({ children }: LayoutProps<"/">) {
  return (
    <div className="flex min-h-svh flex-col items-center gap-8 bg-muted/40 px-5 py-10 sm:justify-center">
      <Logo />
      <main className="flex w-full justify-center">{children}</main>
    </div>
  );
}
