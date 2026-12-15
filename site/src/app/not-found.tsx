import Link from "next/link";
import { repos } from "@/lib/site-config";
import { developer } from "@/lib/site-config";

/**
 * 404 — rendered by Next.js for any unknown route, in the same visual
 * language as the site (standalone, no site header/footer).
 */
export default function NotFound() {
  return (
    <main data-page="opencode-android" data-unknown="" id="main">
      <a href="#content" className="skip-link">
        Skip to content
      </a>
      <div data-component="not-found" id="content">
        <pre data-slot="code" aria-hidden="true">
          {`┌───────────────────────┐
│  4 0 4  —  NOT FOUND  │
└───────────────────────┘`}
        </pre>
        <h1>This page does not exist</h1>
        <p>
          The URL you opened is not part of OpenCode for Android. Check the address for typos, or head back to
          the homepage — downloads, screenshots, the install guide and the changelog all live there.
        </p>
        <div data-slot="actions">
          <Link href="/" data-slot="primary">
            Back to homepage
          </Link>
          <a href={`${repos.androidRepo}`} target="_blank" rel="noopener noreferrer">
            GitHub repository ↗
          </a>
          <a href={developer.links.telegram} target="_blank" rel="noopener noreferrer">
            Telegram ↗
          </a>
        </div>
      </div>
    </main>
  );
}
