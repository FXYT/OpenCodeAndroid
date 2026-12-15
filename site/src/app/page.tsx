import { headers } from "next/headers";
import { SiteHeader } from "@/components/site-header";
import { SiteSidebar } from "@/components/site-sidebar";
import { Hero } from "@/components/hero";
import { LogoWall } from "@/components/logo-wall";
import { VideoShowcase } from "@/components/video-showcase";
import { WhatSection } from "@/components/what-section";
import { AppScreenshots } from "@/components/app-screenshots";
import { GrowthSection } from "@/components/growth-section";
import { ZenCta } from "@/components/zen-cta";
import { PrivacySection } from "@/components/privacy-section";
import { DownloadSection } from "@/components/download-section";
import { DataSection } from "@/components/data-section";
import { InstallGuide } from "@/components/install-guide";
import { TroubleshootingSection } from "@/components/troubleshooting-section";
import { ChangelogSection } from "@/components/changelog-section";
import { FaqSection } from "@/components/faq-section";
import { DeveloperSection } from "@/components/developer-section";
import { CommunitySection } from "@/components/community-section";
import { ContactSection } from "@/components/contact-section";
import { LegalSection } from "@/components/legal-section";
import { SiteFooter } from "@/components/site-footer";
import { PageProvider, PageViews } from "@/components/page-state";
import { ConsolePage } from "@/components/console-page";
import { DataPage } from "@/components/data-page";

/**
 * OpenCode for Android — a faithful recreation of the CURRENT opencode.ai
 * design, adapted for the Android application: fixed left rail with numbered
 * navigation, OpenMono headings + Inter body copy, hairline-separated
 * two-column sections, a product-card hero row with the official
 * split-button asset menu, the logo wall, huge OpenMono odometer statistics,
 * the official Console band and Data table, and the official two-column
 * footer with the giant outline wordmark. The DOM mirrors the official
 * layout: aside rail + main content column, footer outside the bordered
 * container so the wordmark runs full width. Mobile keeps the top header
 * and stacks the rail into the page flow. Android-specific sections
 * (screenshots, APK download, install guide, troubleshooting, changelog,
 * developer, community, legal) use the official section styling.
 *
 * Like the official site, Console and Data are PAGES: the rail/menu rows
 * swap the content column to the Console page (official /console landing)
 * or the Data page (official /data usage rankings), same tab, hash-driven.
 */
export default async function Page() {
  // Request-scoped CSP nonce from src/middleware.ts — keeps the inline
  // structured-data script valid under the strict script-src policy.
  const nonce = (await headers()).get("x-nonce") ?? undefined;

  return (
    <main data-page="opencode-android" id="main">
      <a href="#content" className="skip-link">
        Skip to content
      </a>
      <PageProvider>
        <div data-component="container">
          <SiteSidebar />
          <div data-component="page-column">
            <SiteHeader />
            <div data-component="content" id="content">
              <PageViews
                home={
                  <>
                    <Hero />
                    <LogoWall />
                    <VideoShowcase />
                    <WhatSection />
                    <AppScreenshots />
                    <GrowthSection />
                    <ZenCta />
                    <PrivacySection />
                    <DownloadSection />
                    <DataSection />
                    <InstallGuide />
                    <TroubleshootingSection />
                    <ChangelogSection />
                    <FaqSection />
                    <DeveloperSection />
                    <CommunitySection />
                    <ContactSection />
                    <LegalSection />
                  </>
                }
                consoleView={<ConsolePage />}
                dataView={<DataPage />}
              />
            </div>
          </div>
        </div>

        <SiteFooter />
      </PageProvider>

      {/* Structured data — factual facts only: what the app is, who builds it,
          where it lives. No ratings/counts we cannot verify. */}
      <script
        type="application/ld+json"
        nonce={nonce}
        // React does not serialize `nonce` into the client render, so the
        // attribute always "mismatches" on hydration — cosmetic only. The
        // nonce is still what the CSP wants on the served HTML.
        suppressHydrationWarning
        dangerouslySetInnerHTML={{
          __html: JSON.stringify({
            "@context": "https://schema.org",
            "@type": "SoftwareApplication",
            name: "OpenCode for Android",
            operatingSystem: "Android",
            applicationCategory: "DeveloperApplication",
            description:
              "The open source AI coding agent for Android. Run OpenCode agents directly from your phone — code, debug, and manage repositories on the go.",
            url: "/",
            author: {
              "@type": "Person",
              name: "Raushan",
              jobTitle: "Developer",
              image: "https://github.com/FXYT.png",
            },
            sameAs: [
              "https://github.com/FXYT/OpenCodeAndroid",
              "https://t.me/OpenCodeAndroid",
              "https://www.instagram.com/_raushan_yt_",
            ],
            isBasedOn: "https://opencode.ai",
          }),
        }}
      />
    </main>
  );
}
