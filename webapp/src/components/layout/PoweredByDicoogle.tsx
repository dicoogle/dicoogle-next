// The Dicoogle logo is bundled with the code rather than served from public/, so a host app
// that replaces public/logo.png with its own branding still shows the Dicoogle mark here.
import dicoogleLogo from "@/assets/dicoogle-logo.png";
import { cn } from "@/utils/cn";

/** "Powered by Dicoogle" attribution, shown on every page regardless of the host's branding. */
export function PoweredByDicoogle({ className }: { className?: string }) {
  return (
    <a
      href="https://www.dicoogle.com"
      target="_blank"
      rel="noopener noreferrer"
      className={cn(
        "inline-flex items-center gap-1.5 text-xs text-muted-foreground hover:text-foreground transition-colors",
        className,
      )}
    >
      <span>Powered by</span>
      <img src={dicoogleLogo} alt="Dicoogle" className="h-3.5 w-auto" />
    </a>
  );
}
