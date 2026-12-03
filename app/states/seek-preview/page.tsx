import { notFound } from "next/navigation";
import SeekPreviewWorkbench from "./workbench";

export default function SeekPreviewStatesPage() {
    if (process.env.NODE_ENV !== "development") notFound();
    return <SeekPreviewWorkbench />;
}
