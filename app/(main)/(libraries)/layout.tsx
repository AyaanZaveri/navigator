import type { ReactNode } from "react";
import { currentLibraryLinks } from "@/lib/server/library-links";
import { LibraryChips } from "@/components/library-chips";

/** Every library page shares this frame. The chip row stays in place while
 * another library loads, so switching never redraws it. */
export default async function LibrariesLayout({ children }: { children: ReactNode }) {
    const { links } = await currentLibraryLinks().catch(() => ({ links: [] }));
    return (
        <div data-chips={links.length > 1 ? "" : undefined} className="group/libraries relative px-[var(--page-gutter)] pt-3 pb-6 max-w-full overflow-hidden">
            {/* The chosen chip names the library, so the page title is then only for
                screen readers. Spacing shows the groups: 32px from the header's search
                field (its 20px padding and 12px here), 24px under the chip row (or the
                title), and the toolbar stays 16px above the grid it controls. */}
            <div className="relative z-10">
                {links.length > 1 && <div className="mb-6"><LibraryChips links={links} /></div>}
                <div className="flex flex-col gap-6">{children}</div>
            </div>
        </div>
    );
}
