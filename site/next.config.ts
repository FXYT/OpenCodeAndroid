import type { NextConfig } from "next";

/**
 * Security-first Next configuration:
 *  - poweredByHeader off — responses no longer advertise the framework.
 *  - productionBrowserSourceMaps off — visitors only ever see the minified
 *    build output; no readable original source ships to the browser.
 *  - Global defense-in-depth headers for every served path (documents, API
 *    routes, static assets). The Content-Security-Policy needs a per-request
 *    nonce and is set in src/middleware.ts instead.
 *  - X-Frame-Options / frame-ancestors intentionally omitted: the sandbox
 *    preview panel embeds this site in a cross-origin iframe and the page
 *    has no authenticated actions worth clickjacking. Lock framing to
 *    'self' once the final production domain is known.
 */
const nextConfig: NextConfig = {
  output: "standalone",
  poweredByHeader: false,
  productionBrowserSourceMaps: false,
  typescript: {
    ignoreBuildErrors: true,
  },
  reactStrictMode: false,
  async headers() {
    return [
      {
        source: "/:path*",
        headers: [
          // Never let browsers MIME-sniff responses into executable content.
          { key: "X-Content-Type-Options", value: "nosniff" },
          // Do not leak full referrer URLs (paths, query strings) cross-origin.
          { key: "Referrer-Policy", value: "strict-origin-when-cross-origin" },
          // Enforce HTTPS for production (ignored over plain http / localhost).
          { key: "Strict-Transport-Security", value: "max-age=63072000; includeSubDomains; preload" },
          // Disable every browser capability this site does not use — except
          // autoplay=(self), which the self-hosted demo reel needs.
          {
            key: "Permissions-Policy",
            value:
              "accelerometer=(), ambient-light-sensor=(), battery=(), camera=(), display-capture=(), encrypted-media=(), geolocation=(), gyroscope=(), magnetometer=(), microphone=(), midi=(), payment=(), usb=(), xr-spatial-tracking=(), autoplay=(self)",
          },
          // Isolate browsing context / mark resources same-origin-only.
          { key: "Cross-Origin-Opener-Policy", value: "same-origin" },
          { key: "Cross-Origin-Resource-Policy", value: "same-origin" },
          { key: "Origin-Agent-Cluster", value: "?1" },
          // No speculative DNS lookups for outbound links.
          { key: "X-DNS-Prefetch-Control", value: "off" },
        ],
      },
    ];
  },
};

export default nextConfig;
