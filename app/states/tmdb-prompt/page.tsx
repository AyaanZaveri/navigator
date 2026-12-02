import { notFound } from "next/navigation";
import { Suspense } from "react";
import TmdbPromptWorkbench from "./workbench";

export default function Page() {
    if (process.env.NODE_ENV !== "development") notFound();
    return <Suspense><TmdbPromptWorkbench /></Suspense>;
}
