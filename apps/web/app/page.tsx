import { Show, UserButton } from "@clerk/nextjs";
import Link from "next/link";
import { Suspense } from "react";
import { Logo } from "@/components/logo";
import { buttonVariants } from "@/components/ui/button";
import { cn } from "@/lib/utils";

const steps = [
  {
    title: "Confirm your profile",
    text: "Upload your resume. You check what we read from it, correct it, and confirm it.",
  },
  {
    title: "See jobs that fit",
    text: "Each job shows why it matches your profile, and what is missing.",
  },
  {
    title: "Get a resume for each job",
    text: "It uses only facts that you confirmed. We never invent a skill, a job or a date.",
  },
  {
    title: "Track every application",
    text: "See what you sent, what needs your attention, and what each employer answered.",
  },
];

const mainLinkStyle = cn(buttonVariants({ size: "lg" }), "mt-8 h-11 px-5 text-base");

const signUpLink = (
  <Link href="/sign-up" className={mainLinkStyle}>
    Create your account
  </Link>
);

export default function LandingPage() {
  return (
    <div className="flex min-h-svh flex-col">
      <header className="mx-auto flex h-16 w-full max-w-5xl items-center justify-between gap-4 px-5">
        <Logo />
        <nav aria-label="Account" className="flex items-center gap-2">
          <Suspense>
            <Show when="signed-out">
              <Link href="/sign-in" className={buttonVariants({ variant: "ghost", size: "lg" })}>
                Sign in
              </Link>
              <Link href="/sign-up" className={buttonVariants({ size: "lg" })}>
                Sign up
              </Link>
            </Show>
            <Show when="signed-in">
              <UserButton />
            </Show>
          </Suspense>
        </nav>
      </header>

      <main className="mx-auto w-full max-w-5xl flex-1 px-5">
        <section className="max-w-2xl py-16 sm:py-24">
          <h1 className="text-4xl font-semibold tracking-tight text-balance sm:text-5xl">
            Find jobs that fit you, and apply with an honest resume.
          </h1>
          <p className="mt-5 text-lg text-pretty text-muted-foreground">
            CareerPilot AI matches jobs to your confirmed profile, helps you prepare a truthful resume for each one, and
            keeps track of every application.
          </p>
          <Suspense fallback={signUpLink}>
            <Show when="signed-in" fallback={signUpLink}>
              <Link href="/overview" className={mainLinkStyle}>
                Open your dashboard
              </Link>
            </Show>
          </Suspense>
          <p className="mt-4 text-sm text-pretty text-muted-foreground">
            We are still building CareerPilot AI. You can create an account now, and the steps below will open one by one.
          </p>
        </section>

        <section aria-labelledby="steps" className="border-t py-14">
          <h2 id="steps" className="text-2xl font-semibold tracking-tight">
            How it will work
          </h2>
          <ol className="mt-8 grid gap-x-10 gap-y-8 sm:grid-cols-2">
            {steps.map((step, index) => (
              <li key={step.title} className="flex gap-4">
                <span
                  aria-hidden="true"
                  className="flex size-8 shrink-0 items-center justify-center rounded-full bg-accent text-sm font-semibold text-accent-foreground"
                >
                  {index + 1}
                </span>
                <div>
                  <h3 className="font-medium">{step.title}</h3>
                  <p className="mt-1 text-muted-foreground">{step.text}</p>
                </div>
              </li>
            ))}
          </ol>
        </section>
      </main>

      <footer className="border-t">
        <p className="mx-auto max-w-5xl px-5 py-6 text-sm text-muted-foreground">
          You decide what is sent to an employer. Nothing goes out without your permission.
        </p>
      </footer>
    </div>
  );
}
