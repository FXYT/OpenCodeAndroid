/**
 * -----------------------------------------------------------------------------
 * Official OpenCode status (server-only, real data)
 * -----------------------------------------------------------------------------
 * The official footer shows a six-bar glyph — one bar per OpenCode service —
 * with each bar's state taken from the official status page
 * (status.opencode.ai). That page embeds every service's 56-bar history
 * server-side; the LAST bar of each service is its current state.
 *
 * This route fetches the official status page, extracts the current state of
 * each of the six services (console, logs, inference, go, payg, free) and
 * returns them with an overall label, exactly the data the official footer
 * glyph represents. Nothing is invented: when the page cannot be reached the
 * route says so and the footer falls back to its neutral glyph.
 *
 * Cache: 5 minutes in memory; the last good payload survives restarts in
 * db/status-cache.json (same pattern as the GitHub / usage caches).
 */

import { NextResponse } from "next/server";

const STATUS_URL = "https://status.opencode.ai/";
const MEMORY_TTL_MS = 5 * 60 * 1000;

/** The six services the official status page tracks, in footer order. */
const SERVICES = ["console", "logs", "inference", "go", "payg", "free"] as const;
type ServiceId = (typeof SERVICES)[number];
type State = "operational" | "degraded" | "outage" | "maintenance" | "unknown";

export type StatusPayload =
  | {
      ok: true;
      source: "live" | "cache";
      fetchedAt: string;
      services: { id: ServiceId; state: State }[];
      overall: "Normal" | "Degraded" | "Outage" | "Maintenance";
    }
  | {
      ok: false;
      reason: "unavailable";
      fetchedAt: string;
      message: string;
    };

let memory: { at: number; payload: StatusPayload } | null = null;

function durablePath(): string {
  return process.cwd() + "/db/status-cache.json";
}

function loadDurable(): StatusPayload | null {
  try {
    // eslint-disable-next-line @typescript-eslint/no-require-imports
    const { readFileSync } = require("fs") as typeof import("fs");
    const parsed = JSON.parse(readFileSync(durablePath(), "utf8")) as { lastGood?: StatusPayload };
    return parsed.lastGood && parsed.lastGood.ok ? parsed.lastGood : null;
  } catch {
    return null;
  }
}

function saveDurable(payload: StatusPayload): void {
  try {
    // eslint-disable-next-line @typescript-eslint/no-require-imports
    const { writeFileSync, renameSync } = require("fs") as typeof import("fs");
    const tmp = durablePath() + ".tmp";
    writeFileSync(tmp, JSON.stringify({ savedAt: new Date().toISOString(), lastGood: payload }));
    renameSync(tmp, durablePath());
  } catch (err) {
    console.warn("[status] durable cache write skipped:", err instanceof Error ? err.message : err);
  }
}

function overallOf(states: State[]): "Normal" | "Degraded" | "Outage" | "Maintenance" {
  if (states.includes("outage")) return "Outage";
  if (states.includes("degraded")) return "Degraded";
  if (states.includes("maintenance")) return "Maintenance";
  return "Normal";
}

async function fetchStatus(): Promise<StatusPayload> {
  const res = await fetch(STATUS_URL, {
    headers: { accept: "text/html" },
    signal: AbortSignal.timeout(12_000),
    cache: "no-store",
  });
  if (!res.ok) throw new Error(`HTTP ${res.status}`);
  const html = await res.text();

  // The status page embeds each bar as
  //   data-status="…" data-service="…"
  // ordered oldest → newest; the last bar per service is "now".
  const latest = new Map<string, string>();
  const re = /data-status="(\w+)"\s+data-service="([\w-]+)"/g;
  for (const m of html.matchAll(re)) {
    latest.set(m[2], m[1]);
  }

  const services = SERVICES.map((id) => ({
    id,
    state: (["operational", "degraded", "outage", "maintenance"].includes(latest.get(id) ?? "")
      ? latest.get(id)
      : "unknown") as State,
  }));

  return {
    ok: true,
    source: "live",
    fetchedAt: new Date().toISOString(),
    services,
    overall: overallOf(services.map((s) => s.state)),
  };
}

export async function GET() {
  const now = Date.now();
  if (memory && now - memory.at < MEMORY_TTL_MS) {
    return NextResponse.json(memory.payload, { headers: { "cache-control": "no-store" } });
  }

  try {
    const payload = await fetchStatus();
    memory = { at: now, payload };
    saveDurable(payload);
    return NextResponse.json(payload, { headers: { "cache-control": "no-store" } });
  } catch (err) {
    const cached = loadDurable();
    if (cached) {
      const payload: StatusPayload = { ...cached, source: "cache" };
      memory = { at: now, payload };
      return NextResponse.json(payload, { headers: { "cache-control": "no-store" } });
    }
    const payload: StatusPayload = {
      ok: false,
      reason: "unavailable",
      fetchedAt: new Date().toISOString(),
      message: err instanceof Error ? err.message : "unknown error",
    };
    memory = { at: now, payload };
    return NextResponse.json(payload, { headers: { "cache-control": "no-store" } });
  }
}
