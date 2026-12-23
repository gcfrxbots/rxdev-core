# RxDev Pebble & Companion App Style Guide

Use this color palette and animation language for **all future Pebble apps and companion Android apps** unless explicitly told otherwise.
*(Do NOT retroactively alter Keepebble or Shutterbeam animations unless requested.)*

## Official Palette
- **Sage:** `#76877D` (Android companion accent) — *do NOT use on Pebble 64-color, as it quantizes to muddy green.*
- **Parchment:** `#F7E5CA` (GColorFromRGB `0xF7, 0xE5, 0xCA`)
- **Skyrim Crimson:** `#713232` (GColorFromRGB `0x71, 0x32, 0x32`)
- **Obsidian:** `#0C0910` (GColorFromRGB `0x0C, 0x09, 0x10`)
- **Pebble 64-Color Rule:** Never use yellow (`0xFFFFAA`, `0xFFAA00`) or green-quantized sage (`0x76877D`). Use `GColorFromRGB(0xF7, 0xE5, 0xCA)`, `GColorWhite`, `GColorFromRGB(0x71, 0x32, 0x32)`, `GColorFromRGB(0xAA, 0x00, 0x00)`, `GColorFromRGB(0xAA, 0x55, 0x00)` (bronze trim), `GColorDarkGray`, `GColorLightGray`, and `GColorFromRGB(0x0C, 0x09, 0x10)`.

## RxDev Animation Principles (11 Rules)
1. **Zero Fades, Sharp Edges:** Never use opacity cross-fades or blur. Stick to hard-edged clipping, solid-color wipes, and pure X/Y slides with a steep ease-out curve (~200–300 ms).
2. **Persistent Accent Anchor:** Keep one bold colored bar (like a side rail) alive across screens. When opening a detail view, animate its bounds so the rail morphs into the top header band rather than pushing a blank new screen.
3. **Coupled Dual-Column Scrolling:** Split list views into a text column and an icon rail driven by the same scroll offset (optionally adding 5–10% parallax), with a notch highlighting the active row.
4. **3-Beat Section Dividers:** When crossing major boundaries (e.g., a new day or category), briefly clear the canvas and animate: (1) a centered dot seed → (2) vector outline morph into an icon → (3) secondary detail strokes + title reveal (~400–600 ms total).
5. **Vector Morphing Icons:** Use thin, uniform-stroke line art (1–2 px) driven by point interpolation (2–4 keyframes, such as PDC/SVG paths) instead of bitmaps or sprite sheets, scaling list icons up into hero icons on detail views.
6. **Header Push Scroll:** Keep the detail header and hero icon inside the vertical scroll container so scrolling down pushes them cleanly offscreen for long-form copy.
7. **Tiny, Springy Overshoot on Icons Only:** While text stays crisp and locked in place, let icons briefly overshoot their target size or position by ~5–10% before snapping back—like a tiny mechanical toy settling into place.
8. **Chunky, Minimalist Proportions:** Use rounded end-caps, simple shapes (dots, arcs, pill lines), and slightly exaggerated silhouettes for vector icons so they read like friendly doodles rather than sterile system glyphs.
9. **Staggered Micro-Pops:** Bring in secondary details (like sun rays, sparkles, or rain streaks) a split second after the main icon settles so each icon feels like it's happily "waking up" or saying hello.
10. **Cheerful, High-Contrast Palette:** Pair crisp light/parchment backgrounds and bold dark outlines with bold accent blocks (or the official RxDev palette above) instead of muted grays or dark gradients.
11. **Playful Geometric Anticipation:** Before a big icon morphs, shrink or simplify it into a tiny round dot for a beat—that brief "blink" gives the transition personality without slowing the app down.
