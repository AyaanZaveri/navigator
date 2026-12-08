"use client";

import { useState, type ComponentProps } from "react";
import { Eye, EyeOff } from "lucide-react";
import { Button } from "@/components/ui/button";
import { cn } from "@/lib/utils";
import { Input } from "./input";

// The two icons stay mounted and cross-fade, so the swap never shifts the button or flashes empty.
const icon = "absolute transition-[opacity,scale,filter] duration-300 ease-[cubic-bezier(0.2,0,0,1)] motion-reduce:transition-[opacity]";
const shown = "opacity-100 scale-100 blur-[0px]";
const hidden = "opacity-0 motion-safe:scale-25 motion-safe:blur-[4px]";

/** A password field with a show and hide button at its end, after the shadcn inline-end input group. */
export function PasswordInput({ className, disabled, id, ...props }: Omit<ComponentProps<typeof Input>, "type">) {
    const [visible, setVisible] = useState(false);
    return (
        <div className="relative">
            <Input {...props} id={id} disabled={disabled} type={visible ? "text" : "password"} className={cn("pr-11", className)}
                autoCapitalize="none" autoCorrect="off" spellCheck={false} />
            {/* 4px inset from the field, so the 12px field corner and this 8px corner stay concentric. */}
            <Button type="button" variant="ghost" size="icon-sm" disabled={disabled}
                className="absolute inset-y-0 right-1 my-auto rounded-[8px] text-muted-foreground hover:text-foreground"
                aria-label="Show password" aria-pressed={visible} aria-controls={id}
                onClick={() => setVisible(current => !current)}>
                <Eye aria-hidden="true" className={cn(icon, visible ? hidden : shown)} />
                <EyeOff aria-hidden="true" className={cn(icon, visible ? shown : hidden)} />
            </Button>
        </div>
    );
}
