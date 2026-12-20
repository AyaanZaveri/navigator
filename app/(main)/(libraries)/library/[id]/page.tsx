import { notFound, redirect } from "next/navigation";
import { loadLibraryPage, LibraryNotFound } from "@/lib/server/library-page";
import { INITIAL_LIBRARY_QUERY } from "@/lib/library-page";
import { addonLibraryHref, currentLibraryLinks } from "@/lib/server/library-links";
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
    currentLibraryLinks().then(result => result.links, () => []),
    loadLibraryPage(id, INITIAL_LIBRARY_QUERY).catch(error => {
      if (error instanceof LibraryNotFound) notFound();
      if (error instanceof Error && "isAuthError" in error && error.isAuthError) redirect("/login");
      throw error;
    }),
  ]);

  const href = addonLibraryHref(id);
  const libraryName = links.find(link => link.href === href)?.name || "Library";

  // The shared layout draws the frame and the chip row above this.
  return (
    <>
      <h1 className="text-3xl font-semibold text-foreground font-poppins group-data-[chips]/libraries:sr-only">{libraryName}</h1>
      <LibraryMediaList key={id} initialPage={libraryItems} addonUrl={id} />
    </>
  );
}
