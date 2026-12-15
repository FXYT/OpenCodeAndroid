import { NextResponse } from "next/server";
import { getUsage } from "@/lib/usage-server";
import { clientIp, rateLimit } from "@/lib/rate-limit";

/**
 * GET /api/usage — OpenCode's official public model-usage dataset, mirrored
 * for the Data page.
 *
 *  - Source of truth: https://opencode.ai/data/index.json (OpenCode's own
 *    published JSON — nothing is computed or invented here).
 *  - Server memory cache (30 min) + durable disk cache (db/usage-cache.json)
 *    keep the page alive when the upstream document is unreachable; cached
 *    responses are flagged source:"cache" so the UI can stamp them honestly.
 *  - Per-IP budget of 60 req/min, matching the other read-only endpoints.
 */
export async function GET(request: Request) {
  const budget = rateLimit(`usage:${clientIp(request)}`, 60, 60_000);
  if (!budget.allowed) {
    return NextResponse.json(
      {
        ok: false,
        reason: "rate-limited",
        fetchedAt: new Date().toISOString(),
        message: "Too many usage-data requests from this connection. Try again shortly.",
        retryAfterSeconds: budget.retryAfterSeconds,
      },
      { status: 429, headers: { "Retry-After": String(budget.retryAfterSeconds), "Cache-Control": "no-store" } },
    );
  }

  const payload = await getUsage();
  const headers: Record<string, string> = {
    "Content-Type": "application/json; charset=utf-8",
    "Cache-Control": payload.ok
      ? payload.source === "live"
        ? "public, s-maxage=1800, stale-while-revalidate=3600"
        : "no-store"
      : "no-store",
  };
  return NextResponse.json(payload, { status: 200, headers });
}
