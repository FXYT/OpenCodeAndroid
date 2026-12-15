import { NextResponse } from "next/server";
import { getContributors } from "@/lib/github-server";
import { clientIp, rateLimit } from "@/lib/rate-limit";

/**
 * GET /api/contributors — public contributor list (login + avatar + profile)
 * for the Open source block's avatar strip, straight from the GitHub REST API.
 * Same cache policy as /api/releases: 10-minute memory TTL, ETag 304s and
 * the durable disk cache — steady-state page visits cost GitHub nothing.
 */
export async function GET(request: Request) {
  const budget = rateLimit(`cont:${clientIp(request)}`, 60, 60_000);
  if (!budget.allowed) {
    return NextResponse.json(
      {
        ok: false,
        fetchedAt: new Date().toISOString(),
        reason: "rate-limited",
        message: "Too many contributor-data requests from this connection. Try again shortly.",
        retryAfterSeconds: budget.retryAfterSeconds,
      },
      { status: 429, headers: { "Retry-After": String(budget.retryAfterSeconds), "Cache-Control": "no-store" } },
    );
  }

  const payload = await getContributors();
  const headers: Record<string, string> = {
    "Content-Type": "application/json; charset=utf-8",
    "Cache-Control": payload.ok ? "public, s-maxage=600, stale-while-revalidate=1800" : "no-store",
  };
  return NextResponse.json(payload, { status: 200, headers });
}
