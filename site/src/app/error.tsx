"use client";

import { RefreshIcon } from "@/components/icons";

/**
 * Route error boundary — shown when rendering fails unexpectedly on the
 * client. Offers a retry; keeps the site's visual language.
 */
export default function Error({ error, reset }: { error: Error & { digest?: string }; reset: () => void }) {
  return (
    <main data-page="opencode-android" data-unknown="" id="main">
      <div data-component="not-found" id="content">
        <pre data-slot="code" aria-hidden="true">
          {`┌─────────────────────────┐
│  5 0 0  —  ERROR        │
└─────────────────────────┘`}
        </pre>
        <h1>Something went wrong</h1>
        <p>
          An unexpected error occurred while rendering this page. Retrying usually fixes it. If it keeps
          happening, please report it on GitHub — include the digest below if there is one.
        </p>
        {error.digest ? (
          <p data-slot="digest">
            digest: <code>{error.digest}</code>
          </p>
        ) : null}
        <div data-slot="actions">
          <button type="button" data-slot="primary" onClick={reset}>
            <RefreshIcon width={16} height={16} />
            Try again
          </button>
          <a href="https://github.com/FXYT/OpenCodeAndroid/issues" target="_blank" rel="noopener noreferrer">
            Report on GitHub ↗
          </a>
        </div>
      </div>
    </main>
  );
}
