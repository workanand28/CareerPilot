import { SendIcon } from "lucide-react";
import Link from "next/link";

export function Logo() {
  return (
    <Link href="/" className="flex items-center gap-2 rounded-md font-semibold tracking-tight">
      <span className="flex size-7 items-center justify-center rounded-md bg-primary text-primary-foreground">
        <SendIcon aria-hidden="true" className="size-4" />
      </span>
      CareerPilot AI
    </Link>
  );
}
