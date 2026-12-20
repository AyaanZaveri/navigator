import type { ReactNode } from "react";
import { currentLibraryLinks } from "@/lib/server/library-links";
import { LibraryChips } from "@/components/library-chips";

/** Every library page shares this frame. The chip row stays in place while
 * another library loads, so switching never redraws it. */
export default async function LibrariesLayout({ children }: { children: ReactNode }) {
    const { links } = await currentLibraryLinks().catch(() => ({ links: [] }));
    return (
        <div className="relative px-[var(--page-gutter)] py-6 max-w-full overflow-hidden">
            {/* 20px under the header keeps the count with the controls it describes. */}
            <div className="relative z-10 flex flex-col gap-5">
                {links.length > 1 && <LibraryChips links={links} />}
                {children}
            </div>
        </div>
    );
}
