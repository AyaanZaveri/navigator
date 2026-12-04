"use client";

// shadcn/ui Input OTP (base-nova), styled with Navigator's text field tokens:
// 12px outer corners, the text input fill and border, and the shared focus ring.
import * as React from "react";
import { OTPInput, OTPInputContext } from "input-otp";
import { MinusIcon } from "lucide-react";

import { cn } from "@/lib/utils";

function InputOTP({
    className,
    containerClassName,
    ...props
}: React.ComponentProps<typeof OTPInput> & {
  containerClassName?: string
}) {
    return (
        <OTPInput
            data-slot="input-otp"
            containerClassName={cn(
                "cn-input-otp flex items-center has-disabled:opacity-50",
                containerClassName
            )}
            spellCheck={false}
            className={cn("disabled:cursor-not-allowed", className)}
            {...props}
        />
    );
}

function InputOTPGroup({ className, ...props }: React.ComponentProps<"div">) {
    return (
        <div
            data-slot="input-otp-group"
            className={cn(
                "flex items-center rounded-[12px]",
                className
            )}
            {...props}
        />
    );
}

function InputOTPSlot({
    index,
    masked = false,
    className,
    ...props
}: React.ComponentProps<"div"> & {
  index: number
  /** Show a dot instead of the character, for PINs and other secrets. */
  masked?: boolean
}) {
    const inputOTPContext = React.useContext(OTPInputContext);
    const { char, hasFakeCaret, isActive } = inputOTPContext?.slots[index] ?? {};

    return (
        <div
            data-slot="input-otp-slot"
            data-active={isActive}
            className={cn(
                "relative flex size-14 items-center justify-center border-y border-r border-[var(--text-input-border)] bg-[var(--text-input-fill)] text-xl font-medium text-foreground tabular-nums transition-[color,border-color,box-shadow] duration-200 ease-in-out outline-none motion-reduce:transition-none first:rounded-l-[12px] first:border-l last:rounded-r-[12px] aria-invalid:border-destructive data-[active=true]:z-10 data-[active=true]:border-ring data-[active=true]:ring-[3px] data-[active=true]:ring-ring/22 data-[active=true]:aria-invalid:border-destructive data-[active=true]:aria-invalid:ring-destructive/20 dark:aria-invalid:border-destructive/50 dark:data-[active=true]:aria-invalid:ring-destructive/40",
                className
            )}
            {...props}
        >
            {char && (masked ? <span aria-hidden="true" className="size-2.5 rounded-full bg-current" /> : char)}
            {hasFakeCaret && (
                <div className="pointer-events-none absolute inset-0 flex items-center justify-center">
                    <div className="h-6 w-px animate-caret-blink bg-foreground motion-reduce:animate-none" />
                </div>
            )}
        </div>
    );
}

function InputOTPSeparator({ ...props }: React.ComponentProps<"div">) {
    return (
        <div
            data-slot="input-otp-separator"
            className="flex items-center text-muted-foreground [&_svg:not([class*='size-'])]:size-4"
            role="separator"
            {...props}
        >
            <MinusIcon />
        </div>
    );
}

export { InputOTP, InputOTPGroup, InputOTPSlot, InputOTPSeparator };
