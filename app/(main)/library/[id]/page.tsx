import { notFound, redirect } from "next/navigation";
import { loadLibraryPage, LibraryNotFound } from "@/lib/server/library-page";
import { INITIAL_LIBRARY_QUERY } from "@/lib/library-page";
import { getAuthData } from "@/lib/server/auth";
import { addonLibraryHref, loadLibraryLinks } from "@/lib/server/library-links";
import { LibraryChips } from "@/components/library-chips";
import { LibraryMediaList } from "@/components/library-media-list";

export default async function LibraryPage({
  params,
}: {
  params: Promise<{ id: string }>;
}) {
  const { id: encodedId } = await params;
  // The library ID is an add-on URL. Next keeps the segment percent-encoded.
  let id: string;
  try {
    id = decodeURIComponent(encodedId);
  } catch {
    notFound();
  }

  const [links, libraryItems] = await Promise.all([
    getAuthData().then(session => loadLibraryLinks(session)).then(result => result.links, () => []),
    loadLibraryPage(id, INITIAL_LIBRARY_QUERY).catch(error => {
      if (error instanceof LibraryNotFound) notFound();
      if (error instanceof Error && "isAuthError" in error && error.isAuthError) redirect("/login");
      throw error;
    }),
  ]);

  const href = addonLibraryHref(id);
  const libraryName = links.find(link => link.href === href)?.name || "Library";

  return (
    <div className="relative px-[var(--page-gutter)] py-6 max-w-full overflow-hidden">
      {/* 20px under the header keeps the count with the controls it describes. */}
      <div className="relative z-10 flex flex-col gap-5">
        {links.length > 1 && <LibraryChips links={links} selected={href} />}
        <div>
          <h1 className="mb-1 text-3xl font-semibold text-foreground font-poppins">
            {libraryName}
          </h1>
          <p className="text-sm font-medium tabular-nums text-foreground/80">
            {libraryItems.totalLibraryCount} {libraryItems.totalLibraryCount === 1 ? "item" : "items"}
          </p>
        </div>
        <LibraryMediaList key={id} initialPage={libraryItems} addonUrl={id} />
      </div>
    </div>
  );
}
