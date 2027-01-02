# WGAccel — Graphic Design Specification (`v1`)

> **Constraints:** Zero external dependencies (pure `Canvas` / `Pixels` rendering + PNG assets), compatible with **Minecraft 1.21.1 & 26.1.2** (NeoForge & Fabric).  
> **Scope:** Unify all visual surfaces (`logo.png`, `wga_button.png`, `WgaScreen`, `LoadingPanel`, `VoxyOverlay`, `RingDial`, `LodViewLegend`, `WgaChat`) around one cohesive palette and motion motif.

---

## 1. Color Palette: **Bronze, Brass & Jade** (`WgaTheme.java`)

Anchored in the **FreeTerraForged / ReTerraForged** visual family (warm dark background + forged gold/brass) with **jade** as WGAccel's unique signature accent. Red/orange hues are **strictly reserved** for pauses, warnings, and errors so they are never confused with active/brand accents.

| Token | Hex | ARGB (default) | Role |
| :--- | :--- | :--- | :--- |
| `BG` | `#12100F` | `0xFF12100F` | Main screen background, progress rail background |
| `PANEL` | `#1A1614` | `0xE61A1614` | Card surfaces (`LoadingPanel`, `WgaScreen`, `VoxyOverlay` `0xD9` / `0xC0`) |
| `SURFACE` | `#231E1B` | `0xFF231E1B` | Hover states, input fields, secondary surfaces |
| `BORDER` | `#362E29` | `0xFF362E29` | Card borders, divider lines, inactive tracks |
| `GOLD` | `#EAB951` | `0xFFEAB951` | Brand accent (active tab, side stripe, section headers) |
| `GOLD_BRIGHT` | `#FFDC7A` | `0xFFFFDC7A` | Key titles, main `»` arrowhead, active/compiling items |
| `GOLD_DEEP` | `#A67622` | `0xFFA67622` | Gold trail start, lower bevel |
| `JADE` | `#3EC78A` | `0xFF3EC78A` | Unique WGAccel accent (GPU, horizon, active switches, orbital arc) |
| `JADE_SOFT` | `#1B3B2E` | `0xFF1B3B2E` | GPU/API badge background, jade trail start |
| `OK` / `INFO` | `#4CC9F0` | `0xFF4CC9F0` | Completed / validated / `ON` states (distinct from jade & alerts) |
| `WARN` | `#F5A524` | `0xFFF5A524` | Paused, restart required, CPU/GPU ≥ 80% |
| `ERR` | `#E5484D` | `0xFFE5484D` | Error, disabled (`OFF`), CPU/GPU ≥ 95% |
| `TEXT` | `#EAE5DF` | `0xFFEAE5DF` | Primary text |
| `MUTED` | `#9A8F86` | `0xFF9A8F86` | Secondary labels, descriptions |
| `OUTLINE` | `#0B0A09` | `0xFF0B0A09` | Dark backing outline for arrowheads & pixel icons |

> **Semantic rule:** `OK` (`#4CC9F0`) = completed/validated · `JADE` (`#3EC78A`) = GPU/cache/horizon · `GOLD_BRIGHT` (`#FFDC7A`) = in-progress/changed · `WARN` (`#F5A524`) = paused/attention · `ERR` (`#E5484D`) = error/`OFF`.

---

## 2. Finalized PNG Assets

### 2.1 Main Mod Logo — `common/src/main/resources/logo.png` (`128×128`) & `common/src/main/resources/assets/wgaccel/textures/gui/logo.png` (`96×96`)
- **Approved variant:** **`Fusion` with FreeTerraForged's 3-peak faceted golden mountain** (matched to `freeterraforged`'s `logo.png`).
- **Exact composition (centered on `(64, 60)`, 4× supersampled anti-aliasing, zero edge artifacts):**
  - Rounded square frame (`x=4, y=4, w=120, h=120, rx=24`), gradient `#231E1B → #12100F`, `#EAB951` `3.2px` stroke, inner hairline `#FFDC7A` at 15% opacity.
  - Outer orbital ring (`cx=64, cy=60, r=43`): dark track `#362E29`, active gradient arc (`154° → 311°`, `#3EC78A → #FFDC7A`) ending cleanly behind the jade trailing chevron, with the bold gold arrowhead locked to the exact tangent at `322°`.
  - Thin inner ring (`cx=64, cy=60, r=33`, `#EAB951` at 21% opacity, `2px`).
  - Symmetric **3-peak faceted golden mountain** (base `y=81`, tall central foreground peak at `x=64, y=33`, mirrored flanking peaks at `(43, 52)` and `(85, 52)`, stepped outer foothills, sunlit left ridges and sculpted dark-gold right planes).
  - Bottom `Horizon` trail bar (`x=16..102, y=86..93.5`, `#12100F` fill with `#A67622` border, inner gradient stopping cleanly under the trailing jade chevron) + **protruding dual-scale arrowhead** at `(101.5, 89.75)`.

### 2.2 Options Button Icon — `common/src/main/resources/assets/wgaccel/textures/gui/wga_button.png` (`20×20`)
- **Approved variant:** **`A · 1 pic`** (no orbital ring at `20×20` for maximum readability at `1:1`; pure pixel art matching the sculpted FTF central peak of `logo.png`).
- **Color map:**
  - `.` transparent · `O` `#0B0A09` · `B` `#12100F` · `b` `#A67622` · `g` `#EAB951` · `G` `#FFDC7A` · `H` `#FFF1B8` · `d` `#A67622` · `m` `#785116` · `D` `#4E340C` · `j` `#1B3B2E` · `J` `#3EC78A`
- **Exact `20×20` pixel grid:**
```text
..bGGGGGGGGGGGGGGb..
.gBBBBBBBBBBBBBBBBg.
bBBBBBBBBOOBBBBBBBBb
bBBBBBBBOHdOBBBBBBBb
bBBBBBBOHGdDOBBBBBBb
bBBBBBOHGgdmDOBBBBBb
bBBBBOHGGgdmDDOBBBBb
bBBBOHGGggdmmDDOBBBb
bBBOHGGgggdmmDDDOBBb
bBOGGGggggdmmmDDDOBb
bBBBBBBBBBBBBBBBBBBb
bBBBBBBBBBBBBBBBBBBb
bBBBBBBBBBBBBOGOBBBb
bBBBBBBBBBBJBOOGOBBb
bBBjjjJJJJBBJBOOGOBb
bBBjjjJJJJBBJBOOGOBb
bBBBBBBBBBBJBOOGOBBb
bBBBBBBBBBBBBOGOBBBb
.gBBBBBBBBBBBBBBBBg.
..bbbbbbbbbbbbbbbb..
```
- **Verified alignment:** center ridge splits cleanly between `x=9` (lit) and `x=10` (shaded); small jade chevron `J` at `x = [11, 12, 12, 11]` (rows `13..16`) separated from the jade trail bar (`x = 3..9`); bold gold chevron `G` at `x = [14, 15, 16, 16, 15, 14]` (rows `12..17`).

---

## 3. Signature Motif: Trail + Protruding Dual-Scale Arrowhead

Implement once in `Canvas` as `progressBar(x, y, width, height, fraction, startColor, endColor, trailColor, active, paused)`:
- **Rail:** `#12100F` (or `0x28FFFFFF` on HUD), `4px` tall in `VoxyOverlay`, `6px` tall in `LoadingPanel`.
- **Fill:** Horizontal `fillGradient` from `startColor` (`GOLD_DEEP` or `JADE_SOFT`) to `endColor` (`GOLD_BRIGHT` or `JADE`).
- **Dual-scale chevron head (shown only while `active && fraction < 1.0`):**
  - Drawn via `canvas.fill(...)` (**no Unicode glyphs**).
  - Protrudes **`±2px` to `±3px`** above and below the thin rail.
  - **Small trailing chevron** (`trailColor`, `-4px` behind head, gently pulsing opacity `0.35 ↔ 0.92` and `±1px` when not paused).
  - **Bold leading chevron** (`endColor` with `1px` `OUTLINE` `#0B0A09` backing).
- **At `100%`:** Hide chevrons and switch rail fill to `OK` (`#4CC9F0`).

---

## 4. File-by-File Implementation Plan

| Priority | File | Planned Changes |
| :---: | :--- | :--- |
| **1** | `common/src/main/java/com/wgaccel/client/WgaTheme.java` *(new)* | Centralize all color constants from Section 1. |
| **1** | `versions/{1.21.1,26.1.2}/common/src/main/java/com/wgaccel/client/Canvas.java` | Add `fillGradient`, `hLine`, `vLine`, `card(x,y,w,h,accent)`, `badge(...)`, `dualChevron(...)`, `progressBar(...)`, and crisp pixel micro-icons (`check`, `cross`, `dot`, `pause`). |
| **1** | `common/src/main/resources/logo.png` & `.../textures/gui/wga_button.png` | Replace with **`Fusion` (`128×128`)** and **`A · 1 pic` (`20×20`)**. |
| **1** | `common/src/main/java/com/wgaccel/client/LogoButton.java` | Brass (`GOLD`) hover/focus border instead of plain white. |
| **2** | `common/src/main/java/com/wgaccel/client/LoadingPanel.java` | 3 `WgaTheme` cards (top bar + `Hardware` + `GPU programs`/`Settings`); right card in a true 2-column layout **clamped to available width** so it never overlaps the vanilla chunk map; pixel micro-icons replacing `✔ ✖ … →`; `progressBar` with **protruding dual-scale chevron + gradient sweep**. |
| **2** | `common/src/main/java/com/wgaccel/client/LodViewLegend.java` | Unified `WgaTheme` card with side stripe; **diagonal stripes** on `STRIPES` swatches matching `(p.x + p.y)` in `LodViewRender`/`AfaicsView`; `1px` swatch borders; section dividers. |
| **2** | `common/src/main/java/com/wgaccel/client/VoxyOverlay.java` & `RingDial.java` | Apply `WgaTheme`, **anti-jitter** width stabilization, smooth `fade-out` near `DONE_SHOWN_NANOS`, CPU/GPU micro-gauges, **protruding dual-scale chevron** bars, distinct active vs. waiting ring tracks, and a **look-direction FOV cone** in `RingDial`. |
| **3** | `common/src/main/java/com/wgaccel/client/WgaScreen.java` | Grouped sidebar (*General / Acceleration / Distant land / Tools*) on wide windows (compact tabs otherwise); header with `logo.png` + version; fix `Config` warning banner check to include `!GPU_IMPROVEMENTS`; segmented controls for presets/API/AUTO-MANUAL; `CanvasButton` toggle switches; parent→child connector lines (`needs`); search + `Changed` filter pill; smooth scrolling **without `rebuildWidgets()`**, draggable scrollbar, top/bottom fade; `✓ Copied` feedback on `System info`. |
| **3** | `common/src/main/java/com/wgaccel/WgaChat.java` & `neoforge/src/main/resources/META-INF/neoforge.mods.toml` | Colored `[WGA]` chat prefix by severity; update NeoForge mod description to match `fabric.mod.json`. |

---

## 5. Deferred for Later
- **Gackle mascot** (cute `16×16` pixel-art forge dragonling that occasionally peeks from card edges and plays a pitched vanilla Minecraft sound when clicked; *Classic* and *Forger/goggles* variants explored).
