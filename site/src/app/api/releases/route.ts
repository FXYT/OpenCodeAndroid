import { NextResponse } from "next/server";
import { getReleases } from "@/lib/github-server";
import { clientIp, rateLimit } from "@/lib/rate-limit";

/**
 * GET /api/releases — live OpenCode Android release data from GitHub.
 *
 * Public surface is read-only and parameterless:
 *  - The old ?refresh=1 quota bypass is gone. Freshness is governed entirely
 *    by the server-side cache policy (10 min memory TTL, ETag 304s, durable
 *    disk cache) — no caller can force extra GitHub API traffic.
 *  - Per-IP budget of 60 requests/min; a page visit costs one request, so
 *    normal browsing never sees this. Scripted hammering gets 429 +
 *    Retry-After.
 *
 * Successful payloads are cached in memory for 10 minutes and marked
 * cacheable so a CDN (e.g. Cloudflare) can absorb most traffic without
 * hitting GitHub at all.
 */
export async function GET(request: Request) {
  const budget = rateLimit(`rel:${clientIp(request)}`, 60, 60_000);
  if (!budget.allowed) {
    return NextResponse.json(
      {
        ok: false,
        fetchedAt: new Date().toISOString(),
        reason: "rate-limited",
        message: "Too many release-data requests from this connection. Try again shortly.",
        retryAfterSeconds: budget.retryAfterSeconds,
      },
      { status: 429, headers: { "Retry-After": String(budget.retryAfterSeconds), "Cache-Control": "no-store" } },
    );
  }

  const payload = await getReleases();

  const headers: Record<string, string> = {
    "Content-Type": "application/json; charset=utf-8",
    // CDN-friendly: origin memory-cache handles bursts; failure payloads must
    // not be cached long anywhere.
    "Cache-Control": payload.ok ? "public, s-maxage=600, stale-while-revalidate=1800" : "no-store",
  };
  return NextResponse.json(payload, { status: 200, headers });
}
