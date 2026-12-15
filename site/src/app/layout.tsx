import type { Metadata, Viewport } from "next";
import { headers } from "next/headers";
import "./globals.css";
import { site } from "@/lib/site-config";
import { Analytics } from "@/components/analytics";

export const metadata: Metadata = {
  metadataBase: new URL(site.url),
  title: {
    default: "OpenCode for Android | Run OpenCode Agents From Your Phone",
    template: "%s | OpenCode for Android",
  },
  description: site.description,
  applicationName: site.name,
  keywords: [
    "OpenCode",
    "OpenCode Android",
    "AI coding agent",
    "code on Android",
    "APK",
    "open source",
    "touch-first",
    "Claude",
    "GPT",
    "Gemini",
  ],
  authors: [{ name: "Raushan", url: "https://github.com/FXYT/OpenCodeAndroid" }],
  creator: "Raushan",
  formatDetection: { telephone: false },
  alternates: { canonical: "/" },
  icons: {
    icon: [
      { url: "/favicon-96x96.png", sizes: "96x96", type: "image/png" },
      { url: "/favicon.ico", sizes: "any" },
    ],
    apple: "/apple-touch-icon.png",
  },
  openGraph: {
    type: "website",
    siteName: site.name,
    url: "/",
    title: "OpenCode for Android | Run OpenCode Agents From Your Phone",
    description: site.description,
    images: [{ url: "/social-share.png", width: 1200, height: 630, alt: "OpenCode for Android" }],
  },
  twitter: {
    card: "summary_large_image",
    title: "OpenCode for Android | Run OpenCode Agents From Your Phone",
    description: site.description,
    images: ["/social-share.png"],
  },
  robots: {
    index: true,
    follow: true,
    googleBot: { index: true, follow: true, "max-image-preview": "large", "max-snippet": -1 },
  },
};

export const viewport: Viewport = {
  width: "device-width",
  initialScale: 1,
  colorScheme: "light dark",
  themeColor: [
    { media: "(prefers-color-scheme: light)", color: "#fbfbfb" },
    { media: "(prefers-color-scheme: dark)", color: "#0c0c0c" },
  ],
};

// The official footer theme toggle persists "light" | "dark" | "system" in
// localStorage. This pre-paint script applies the saved choice before the
// first render so there is no theme flash; strict CSP requires the nonce.
const themeInitScript = `(()=>{try{const t=localStorage.getItem("opencode-theme");if(t==="light"||t==="dark")document.documentElement.dataset.theme=t;}catch{}})()`;

export default async function RootLayout({
  children,
}: Readonly<{
  children: React.ReactNode;
}>) {
  // Request-scoped CSP nonce (src/middleware.ts) — the pre-paint theme
  // script is inline, so under the strict script-src policy it must carry
  // the same nonce as every other inline script.
  const nonce = (await headers()).get("x-nonce") ?? undefined;

  return (
    <html lang="en" dir="ltr" suppressHydrationWarning>
      <head>
        {/* Pre-paint theme application — see themeInitScript above. */}
        <script
          {...(nonce ? { nonce } : {})}
          // React does not serialize `nonce` into the client render — the
          // same cosmetic hydration caveat as the JSON-LD block in page.tsx.
          suppressHydrationWarning
          dangerouslySetInnerHTML={{ __html: themeInitScript }}
        />
      </head>
      <body>
        {children}
        {/* Privacy-friendly analytics — inactive unless env vars are set. */}
        <Analytics />
      </body>
    </html>
  );
}
