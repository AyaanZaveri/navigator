"use client";

import { createContext, useContext } from "react";

// Standalone player consumers retain their existing behavior. The app shell
// always supplies its server-verified account state through AccountProvider.
export interface AccountAccess {
    authenticated: boolean;
    requestSignIn: () => void;
    /** True when this path needs an account that the visitor does not have. */
    requiresSignIn: (_path: string) => boolean;
    /** True when Jellyfin is the only service signed in. Home and Search then use the Jellyfin library. */
    jellyfinOnly?: boolean;
}

export const AccountContext = createContext<AccountAccess>({
    authenticated: true,
    requestSignIn: () => {},
    requiresSignIn: () => false,
});

export function useAccountAccess() {
    return useContext(AccountContext);
}
