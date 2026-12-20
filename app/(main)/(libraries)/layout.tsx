import type { ReactNode } from "react";
import { currentLibraryLinks } from "@/lib/server/library-links";
import { LibraryChips } from "@/components/library-chips";

/** Every library page shares this frame. The chip row stays in place while
 * another library loads, so switching never redraws it. */
export default async function LibrariesLayout({ children }: { children: ReactNode }) {
    const { links } = await currentLibraryLinks().catch(() => ({ links: [] }));
    return (
        <div className="relative px-[var(--page-gutter)] py-6 max-w-full overflow-hidden">
            {/* Spacing shows the groups: 32px sets the chip row (navigation) apart from
                the library, 24px sets the title apart from the toolbar, and the toolbar
                stays 16px above the grid it controls. */}
            <div className="relative z-10">
                {links.length > 1 && <div className="mb-8"><LibraryChips links={links} /></div>}
                <div className="flex flex-col gap-6">{children}</div>
            </div>
        </div>
    );
}
