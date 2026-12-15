import { NextResponse, type NextRequest } from "next/server";
import { clientIp, rateLimit } from "@/lib/rate-limit";

/**
 * -----------------------------------------------------------------------------
 * Middleware — per-request Content-Security-Policy nonce + document budget
 * -----------------------------------------------------------------------------
 * Every document/API request gets:
 *  1. A fresh cryptographic nonce. Next.js picks it up from the CSP request
 *     header and stamps its own bootstrap scripts; page components read
 *     `x-nonce` for their inline scripts (JSON-LD). With `strict-dynamic`,
 *     script injection attacks (XSS) cannot execute — nothing runs without
 *     the request-scoped nonce, and nothing can fall back to `unsafe-inline`.
 *  2. A per-IP request budget (240/min) so flood scraping costs the attacker
 *     their connection instead of the server's time.
 *
 * Framing is intentionally NOT locked (no X-Frame-Options/frame-ancestors):
 * the sandbox preview panel embeds the site in a cross-origin iframe, and
 * the page has no authenticated actions worth clickjacking. Lock
 * frame-ancestors once the final production domain is known.
 */

const PAGE_RATE = { limit: 240, windowMs: 60_000 };

function makeNonce(): string {
  const bytes = crypto.getRandomValues(new Uint8Array(16));
  let binary = "";
  for (const byte of bytes) binary += String.fromCharCode(byte);
  return btoa(binary);
}

function buildCsp(nonce: string): string {
  const isDev = process.env.NODE_ENV !== "production";

  // Optional opt-in analytics (src/components/analytics.tsx): when the
  // operator sets NEXT_PUBLIC_UMAMI_SRC, exactly that origin is allowed —
  // never a wildcard. Unset (default) → no third-party script at all.
  let umamiOrigin = "";
  const umamiSrc = process.env.NEXT_PUBLIC_UMAMI_SRC;
  if (umamiSrc) {
    try {
      umamiOrigin = new URL(umamiSrc).origin;
    } catch {
      umamiOrigin = "";
    }
  }

  const scriptSrc =
    [
      "'self'",
      `'nonce-${nonce}'`,
      "'strict-dynamic'",
      // React Fast Refresh / Turbopack HMR need eval — development only.
      isDev ? "'unsafe-eval'" : "",
      umamiOrigin,
    ]
      .filter(Boolean)
      .join(" ");

  const connectSrc =
    ["'self'", isDev ? "ws:" : "", umamiOrigin].filter(Boolean).join(" ");

  return [
    "default-src 'self'",
    `script-src ${scriptSrc}`,
    // React inline style attributes and the framework's injected styles.
    "style-src 'self' 'unsafe-inline'",
    "img-src 'self' data: https://github.com https://avatars.githubusercontent.com",
    "media-src 'self'",
    "font-src 'self'",
    `connect-src ${connectSrc}`,
    // Everything below removes whole classes of injection vectors.
    "object-src 'none'",
    "base-uri 'self'",
    "form-action 'none'",
    "frame-src 'none'",
    // Production only: any http:// subresource is upgraded to https://.
    // (Would break the http dev server, so it is skipped there.)
    isDev ? "" : "upgrade-insecure-requests",
  ]
    .filter(Boolean)
    .join("; ");
}

export function middleware(request: NextRequest) {
  const pageBudget = rateLimit(`page:${clientIp(request)}`, PAGE_RATE.limit, PAGE_RATE.windowMs);
  if (!pageBudget.allowed) {
    return new NextResponse("Too many requests — slow down.", {
      status: 429,
      headers: {
        "Content-Type": "text/plain; charset=utf-8",
        "Retry-After": String(pageBudget.retryAfterSeconds),
        "Cache-Control": "no-store",
      },
    });
  }

  const nonce = makeNonce();
  const csp = buildCsp(nonce);

  const requestHeaders = new Headers(request.headers);
  requestHeaders.set("x-nonce", nonce);
  // Next.js reads this request header and propagates the nonce to every
  // framework script it injects.
  requestHeaders.set("Content-Security-Policy", csp);

  const response = NextResponse.next({ request: { headers: requestHeaders } });
  response.headers.set("Content-Security-Policy", csp);
  return response;
}

export const config = {
  matcher: [
    // Documents and API routes. Static assets (anything with a file
    // extension) are excluded — they carry no markup to protect and the
    // global headers from next.config.ts still apply to them.
    "/((?!_next/static|_next/image|favicon.ico|.*\\..*).*)",
    "/api/:path*",
  ],
};
