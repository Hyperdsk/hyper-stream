# Product

<!-- impeccable:product-schema 1 -->

## Platform

web

## Users
People who watch films and TV shows and want one free player for every screen they own: phone, tablet, computer and TV. The website should feel like a film-and-TV entertainment destination to them (user's words: "the movie and tv show entertainment website"). Many will need help installing outside an app store (APK sideloading on Android and Android TV, unsigned apps on Mac and Windows).

## Product Purpose
Hyper Stream is a free, open-source media center for macOS, Windows, Linux, Android phones and tablets, and Android TV / Google TV. The website's job is to make people want it, then get it installed and set up on their device.

## Positioning
All three, with equal weight (confirmed by the user):
- One library on every screen: the same app on phone, computer and TV, with optional sync of progress, library, settings and extensions.
- No ads, no analytics, nothing tracking what you watch; free and open source (GPL v3).
- Made for the TV: full remote navigation and a Continue watching row on the Google TV home screen.

## Operating Context
- Video sources come only from third-party extensions the user installs (repositories added by link or short code). The app includes no content and hosts none; the site must never suggest otherwise.
- Players: VLC on desktop (must be installed separately, except in the Flatpak), ExoPlayer on Android.
- Builds are published on GitHub Releases (Hyperdsk/hyper-stream); the app updates itself from Settings → Updates.
- A demo provider with free open movies (Big Buck Bunny, Tears of Steel) lets people try the app without extensions.

## Capabilities and Constraints
- Downloads: one APK for all Android devices; macOS .dmg for Apple silicon and Intel; Windows .msi and portable .zip; Linux .flatpak, .deb, .tar.gz.
- The macOS app isn't notarized; Windows builds are unsigned.
- Website stack: Nuxt 4 + Vue in `website/`, prerendered static, deployed on Vercel; GSAP for motion.
- Do not mention CloudStream anywhere on the website (user decision).

## Brand Commitments
- Name: "Hyper Stream" (two words in prose).
- Icon: the HS monogram on brand blue #0A47F8 (`branding/hyperstream-icon.svg`).
- Palette chosen by the user: cobalt + cyan (cobalt #0A47F8, cyan #3DD6F5).

## Evidence on Hand
- Real app screenshots made with the demo provider: `website/public/screens/home.jpg`, `website/public/screens/player.jpg`. They show Tears of Steel and Big Buck Bunny (© Blender Foundation, CC BY 3.0, credit required).
- Team: Hyper Stream's own GitHub contributors, read from commit history at build time.
- No testimonials, ratings, download counts or press exist. Do not invent any.

## Product Principles
- Feel like a night at the movies, while being honest that the app brings no content.
- Every screen is first-class: phone, computer and TV.
- Privacy is a feature, stated plainly.
- Getting installed is part of the product: the setup guide must be clear for non-technical people.
