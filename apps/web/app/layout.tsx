import { ClerkProvider } from "@clerk/nextjs";
import { shadcn } from "@clerk/ui/themes";
import type { Metadata } from "next";
import { Geist } from "next/font/google";
import "./globals.css";

const geist = Geist({ subsets: ["latin"], variable: "--font-sans" });

export const metadata: Metadata = {
  title: { default: "CareerPilot AI", template: "%s | CareerPilot AI" },
  description:
    "Find jobs that fit your confirmed profile, prepare a truthful resume for each one, and track every application.",
};

export default function RootLayout({ children }: LayoutProps<"/">) {
  return (
    <html lang="en" className={geist.variable}>
      <body className="antialiased">
        {/* The layer lets the theme's Tailwind classes win over Clerk's own styles. */}
        <ClerkProvider appearance={{ theme: shadcn, cssLayerName: "components" }}>{children}</ClerkProvider>
      </body>
    </html>
  );
}
