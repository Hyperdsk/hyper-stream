---
name: Hyper Stream
description: A free player for every screen, sold like a paperback on a night-time spinner rack.
colors:
  night-ink: "#0b1630"
  night-ink-raised: "#12224a"
  night-ink-high: "#1a2f63"
  cobalt: "#0a47f8"
  cyan: "#3dd6f5"
  cyan-lit: "#6be3fa"
  pulp-ivory: "#f2e6c9"
  paper-ink: "#14213d"
  paper-soft: "#4b4a5e"
  sticker-amber: "#ffb020"
  smoke: "#9fb0d6"
  rack-wire: "#5b6b94"
  footer-ink: "#060d1f"
typography:
  display:
    fontFamily: "Kaushan Script, cursive"
    fontSize: "clamp(64px, 8vw, 132px)"
    fontWeight: 400
    lineHeight: 0.9
  headline:
    fontFamily: "League Gothic Variable, League Gothic, Arial Narrow, sans-serif"
    fontSize: "clamp(44px, 5.6vw, 88px)"
    fontWeight: 400
    lineHeight: 0.95
    letterSpacing: "0.01em"
  title:
    fontFamily: "League Gothic Variable, League Gothic, Arial Narrow, sans-serif"
    fontSize: "30px"
    fontWeight: 400
    lineHeight: 0.95
    letterSpacing: "0.01em"
  title-script:
    fontFamily: "Kaushan Script, cursive"
    fontSize: "30px"
    fontWeight: 400
    lineHeight: 1.05
  body:
    fontFamily: "Barlow, system-ui, sans-serif"
    fontSize: "18px"
    fontWeight: 400
    lineHeight: 1.6
  lede:
    fontFamily: "Barlow, system-ui, sans-serif"
    fontSize: "20px"
    fontWeight: 400
    lineHeight: 1.6
  label:
    fontFamily: "League Gothic Variable, League Gothic, Arial Narrow, sans-serif"
    fontSize: "22px"
    fontWeight: 400
    lineHeight: 1
    letterSpacing: "0.04em"
  fine-print:
    fontFamily: "Barlow, system-ui, sans-serif"
    fontSize: "14px"
    fontWeight: 600
    lineHeight: 1.6
rounded:
  label: "3px"
  card: "4px"
  frame: "6px"
  rack: "10px"
  pill: "50%"
spacing:
  gutter: "clamp(20px, 4vw, 64px)"
  section: "clamp(80px, 10vw, 140px)"
  column-gap: "clamp(28px, 4vw, 64px)"
  card-pad: "24px"
components:
  button-primary:
    backgroundColor: "{colors.cyan}"
    textColor: "{colors.night-ink}"
    typography: "{typography.label}"
    rounded: "{rounded.label}"
    padding: "13px 24px 11px"
  button-primary-hover:
    backgroundColor: "{colors.cyan-lit}"
    textColor: "{colors.night-ink}"
  button-line:
    backgroundColor: "transparent"
    textColor: "{colors.pulp-ivory}"
    rounded: "{rounded.label}"
    padding: "13px 24px 11px"
  button-line-hover:
    backgroundColor: "{colors.pulp-ivory}"
    textColor: "{colors.night-ink}"
  button-small:
    padding: "9px 16px 7px"
  tab:
    backgroundColor: "transparent"
    textColor: "{colors.paper-ink}"
    rounded: "{rounded.label}"
    padding: "14px 22px 11px"
  tab-selected:
    backgroundColor: "{colors.paper-ink}"
    textColor: "{colors.pulp-ivory}"
  download-ticket:
    backgroundColor: "{colors.cyan}"
    textColor: "{colors.night-ink}"
    rounded: "{rounded.label}"
    padding: "14px 18px 12px"
  spin-button:
    backgroundColor: "transparent"
    textColor: "{colors.pulp-ivory}"
    rounded: "{rounded.pill}"
    size: "48px"
  sticker:
    backgroundColor: "{colors.sticker-amber}"
    textColor: "{colors.paper-ink}"
    rounded: "{rounded.pill}"
    size: "74px"
  author-card:
    backgroundColor: "{colors.night-ink}"
    textColor: "{colors.pulp-ivory}"
    rounded: "{rounded.card}"
    padding: "{spacing.card-pad}"
  command-strip:
    backgroundColor: "{colors.paper-ink}"
    textColor: "{colors.pulp-ivory}"
    rounded: "{rounded.card}"
    padding: "10px 10px 10px 16px"
---

# Design System: Hyper Stream

## Overview

**Creative North Star: "The Paperback Rack at Night"**

Hyper Stream sells itself the way a drugstore spinner sold pulp paperbacks: every promise is a cover with a brush-script title, gothic-caps cover lines and a painted scene, and the one you pick turns face-out. The ground is night ink, washed with cobalt light and a fine grain so every surface reads as printed, not rendered. The cover art is never painted: it is real screens from the app, mounted on an ivory plate like a pulp cover's inset illustration.

Density is poster-scale. Headlines are big, condensed and uppercase; paragraphs are few and short, set in a plain humanist sans. Reading surfaces (the setup guide) move onto pulp-ivory paper with dark ink, so the instructions feel like the printed page inside the cover. Motion is physical and page-like: covers swing on their spine, headings press in like ink, cards are dealt, steps drop into place.

The site refuses the streaming-site default: no dimmed poster wall, no centred headline over a gradient, no row of identical feature cards.

**Key Characteristics:**
- Three type voices with fixed jobs: brush script for titles, gothic caps for cover lines and labels, Barlow for reading.
- Night ink + cobalt glow for the world; cyan is the hand-lettered ink; pulp ivory is paper and outline; amber is the exclamation.
- Grain on every painted and paper surface.
- Real app screens as the only artwork.
- Slight rotations (-1 to -4 degrees) on titles, posters and stickers; nothing else tilts.

## Colors

A night palette: deep navy inks, one electric cobalt light source, cyan lettering, warm pulp-paper ivory and a sticker amber.

### Primary
- **Hand-Lettered Cyan** (#3dd6f5): the ink of brush-script titles, the solid fill of primary buttons and download tickets, the face-out cover's frame, focus rings, links on dark ground, list bullets and data bars. Brightens to **Lit Cyan** (#6be3fa) on button hover.
- **Cobalt Light** (#0a47f8): the brand blue, used as light rather than paint: radial glows behind the hero and inside covers, the big step numerals and link colour on ivory paper, the focus ring on paper.

### Secondary
- **Pulp Ivory** (#f2e6c9): default text on night ink, outline buttons, the setup guide's paper, poster captions and cover-plate mounts.

### Tertiary
- **Sticker Amber** (#ffb020): the exclamation. The FREE sticker, the warning band, the emphasised half of each cover's lines, the second hero cover line, and the script tagline under each screen column. Paired with paper ink, never ivory, when it is a fill.

### Neutral
- **Night Ink** (#0b1630): page ground, button text on cyan.
- **Raised Ink** (#12224a) and **High Ink** (#1a2f63): alternating book spines, the team band, avatar backgrounds, scrollbar.
- **Footer Ink** (#060d1f): the footer, the darkest step.
- **Smoke** (#9fb0d6): ledes, notes, hints, secondary text on dark.
- **Rack Wire** (#5b6b94): the rack frame and the poster frame's rim.
- **Paper Ink** (#14213d) and **Paper Soft** (#4b4a5e): headings and body text on ivory paper.
- **Ivory Rule** (rgba(242, 230, 201, .16)): hairline dividers on dark.

### Named Rules
**The Light-Not-Paint Rule.** Cobalt appears as radial glow on night ink (at .55 alpha), never as a flat panel fill on the dark world. Its flat uses live on ivory paper.

**The Amber Exclamation Rule.** Amber marks the loud word or the warning: stickers, the warning band, the emphasised cover line. It never fills a button.

## Typography

**Display Font:** Kaushan Script (with cursive)
**Headline / Label Font:** League Gothic Variable (with League Gothic, Arial Narrow)
**Body Font:** Barlow 400-700 (with system-ui)

All three are self-hosted through @fontsource.

**Character:** a hand-lettered cover title over stacked condensed cover lines, with a plain, sturdy sans for everything people actually read.

### Hierarchy
- **Display** (Kaushan 400, clamp(64px, 8vw, 132px), 0.9, cyan, rotated -4deg): the hero title only; legal pages use a smaller clamp(52px, 6vw, 84px) at -2deg.
- **Cover title** (Kaushan 400, clamp(30px, 6.6cqw, 52px), 0.92, cyan, -4deg): the face-out cover's title.
- **Headline** (League Gothic 400, clamp(44px, 5.6vw, 88px), 0.95, uppercase): every section h2.
- **Cover lines** (League Gothic 400, clamp(30px, 3vw, 46px), 1, uppercase): the hero's stacked promises.
- **Title** (League Gothic 400, 30-44px, uppercase): h3s, step titles (32px), FAQ summaries (34px).
- **Script title** (Kaushan 400, 26-30px): person names on author cards, the shelf's "Take it home.", the brand wordmark.
- **Body** (Barlow 400, 18px / 1.6; 17px under 560px): paragraphs, max 36-46em.
- **Lede** (Barlow 400, 20px, smoke, max 36em): the sentence under each h2.
- **Label** (League Gothic 400, 18-26px, uppercase, .02-.04em): buttons, nav, tabs, table headers, hints, counts.
- **Fine print** (Barlow 600, 14px): file sizes inside buttons, small print, credits (13px).

### Named Rules
**The Three Voices Rule.** Script for titles and names, gothic caps for cover lines and every label, Barlow for sentences. Never set a paragraph in gothic or a label in Barlow.

## Layout

Full-bleed bands with a fluid side gutter (clamp(20px, 4vw, 64px)); no centred max-width container except the FAQ (900px) and legal pages (780px). Sections breathe at clamp(80px, 10vw, 140px) vertical padding. Grids are asymmetric fractions: hero 5fr / 7fr, the player poster 8fr / 4fr, setup guide 7fr / 4fr, team 5fr / 7fr. The three screen columns are equal thirds separated by hairline rules under a 2px ivory top rule, like a newspaper's columns.

The hero runs to min(100svh, 1000px) under a fixed, transparent header that turns to blurred night ink once the page scrolls. The rack sizes itself from its own width with container queries so six books always fit.

Breakpoints: 1080px (poster stacks), 900px (hero stacks title, rack, action, pitch, so phones see the rack first), 860px (nav links hide, all two-column grids stack, guide sidebar unsticks), 560px (tighter rack and steps).

## Elevation & Depth

Depth is physical, as if objects sit on a shelf under one light. Painted objects (covers, spines, the poster frame, the guide sidebar, author cards) cast long, soft, negative-spread drop shadows downward; the page itself stays flat, with grain and radial glows doing the atmosphere. 3D perspective is real on the rack (1600px) and in the scroll motion.

### Shadow Vocabulary
- **Book cast** (`0 12px 24px -10px rgba(0,0,0,.7)`): spines on the rack.
- **Face-out cast** (`0 0 0 3px #3dd6f5, 0 30px 60px -20px rgba(0,0,0,.85)`): the open cover, cyan frame included.
- **Poster cast** (`0 0 0 2px #5b6b94, 0 40px 80px -30px rgba(0,0,0,.9)`): the player poster on the wall.
- **Card cast** (`inset 0 0 0 1px var(--line), 0 20px 40px -24px rgba(0,0,0,.8)`): author cards.
- **Label lift** (`0 10px 24px -12px rgba(0,0,0,.6)`): primary buttons.

### Named Rules
**The One Light Rule.** Every shadow falls straight down with negative spread. No sideways offsets, no coloured glows except the cobalt background light.

## Shapes

Print-cut corners: labels, tabs and tickets at 3px, cards and command strips at 4px, the poster at 6px, the rack frame's top at 10px. Only the spin buttons, the sticker and avatars are round. Rotation is part of the form language: titles at -4deg, the poster at -1deg, captions and the shelf line at -2deg, the sticker at -12deg. Thin rules (1px ivory at .16, 2px solid ivory or paper ink) divide lists, tables and columns instead of boxes.

## Components

### Buttons (inked labels)
- **Shape:** squared label (3px), gothic caps at 26px, baseline-corrected padding (13px 24px 11px).
- **Primary:** solid cyan on night-ink text with the label lift; an optional `<small>` in Barlow 600 14px carries the file size.
- **Hover / Focus:** lifts 2px and tilts -0.6deg, fill brightens to #6be3fa, eased with cubic-bezier(.2,.8,.2,1) over .18s; focus is a 3px cyan outline, offset 3px.
- **Line (secondary):** transparent with a 2px ivory border; hover fills ivory with ink text.
- **Small:** 20px type, 9px 16px 7px padding (header).

### Tabs (setup guide, on paper)
- 2px paper-ink outline labels; the selected tab fills paper ink with ivory text. Hover lifts 2px.

### Download tickets
- Cyan blocks stacked in the guide sidebar: gothic 26px label over Barlow 600 14px version and size. Hover lifts and tilts -0.5deg.

### Navigation
- Gothic caps 22px, ivory at .85 opacity, cyan on hover; a small cyan button ends the row. Brand is the HS icon plus a cyan Kaushan wordmark. Links hide under 860px, leaving the button.

### Cover Rack (signature)
- A wire frame (3px rack-wire, faint vertical slats) holding six books on a shelf. Five show spines (alternating raised/high ink, vertical cyan script title, gothic "No." number); one is face-out at a 2:3 paperback ratio with a smoke gothic tag, a cyan script title, an ivory-mounted app screenshot and two gothic cover lines (second in amber).
- Spins by click, arrow keys or swipe; the chosen cover swings from its spine (rotateY -78 to 0, .75s expo.out). The hero backdrop crossfades to the face-out screen, blurred and masked away from the headline.
- Below: the shelf strip with a script "Take it home." and the amber FREE sticker, then round ivory-outline spin buttons, a gothic hint and a live count.

### Player poster
- The real player screenshot inside a near-black frame with a rack-wire rim, rotated -1deg, with an ivory gothic caption pinned off its bottom edge.

### Setup steps
- Counter-numbered list with 64px cobalt gothic numerals hanging left; gothic step titles; command strips in paper ink with a cyan COPY label; warnings as 2px amber-bordered notes on an amber tint.

### Author cards
- Night-ink cards on the raised-ink band: 92px round avatar ringed in cyan, script name, smoke handle, a gothic commit count in cyan and a 4px cyan share bar.

### Warning band
- Full-bleed amber with paper grain, a gothic headline and Barlow 500 body in paper ink.

### Scroll motion
- GSAP ScrollTrigger, replayed each time a section re-enters: headings press in from below with a skew, the poster unrolls (rotateX 28 to 0, scrubbed), screen columns are dealt, steps drop in, author cards flip from the left edge. Every effect starts from a visible state (opacity .25-.3 minimum) and is off under prefers-reduced-motion.

## Do's and Don'ts

### Do:
- **Do** use real app screenshots as the only artwork, mounted on an ivory plate or a dark poster frame.
- **Do** keep the three type voices to their jobs: Kaushan for titles and names, League Gothic caps for cover lines and labels, Barlow for sentences.
- **Do** lay grain (`--grain` on dark, `--grain-paper` on paper and amber) on every painted and paper surface.
- **Do** move long reading and instructions onto pulp-ivory paper with paper-ink text and cobalt links.
- **Do** keep shadows falling straight down with negative spread.
- **Do** start every scroll effect from a readable state and disable it under reduced motion.

### Don't:
- **Don't** build a dimmed poster wall, a centred headline over a gradient, or a row of identical feature cards.
- **Don't** fill a button with amber or cobalt; buttons are cyan or ivory-outline on dark, paper-ink on paper.
- **Don't** paint flat cobalt panels on the dark world; cobalt is light there.
- **Don't** invent ratings, download counts, testimonials or content the app does not ship.
- **Don't** tilt body text, lists or forms; rotation belongs to titles, posters, captions and stickers.
