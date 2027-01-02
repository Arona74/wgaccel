# Worldgen Accelerator

> [!NOTE]
> **Attribution:** Originally created by **`agneht26-dotcom`** (`v0.9.78`–`v0.11.5`), expanded by **Arona** up through `0.63.3` / `0.63.4`, continued by **`agneht26-dotcom`** from `0.63.4-lab.1` through **`0.64.1`** for **Minecraft 1.21.1 (NeoForge)** with **FreeTerraForged** (`1.0.0010`–`1.0.0032`), **C2ME**, and **OpenCL** as the default GPU backend, then merged back into Arona's line from **`0.64.2`**, which builds for **Minecraft 1.21.1 and 26.1.2 on NeoForge and Fabric** again.

Faster chunk generation for **Minecraft 1.21.1 and 26.1.2 (NeoForge and Fabric)** — built primarily for **FreeTerraForged** (and **Conquest ReTerraForged** on Fabric 26.1.2) and popular worldgen/biome mods, plus GPU-made distant terrain for **Voxy**. Worlds generate **block-for-block identical** to vanilla/FreeTerraForged: every acceleration runs periodic live checks against the standard path and automatically disables any component that differs.

> [!WARNING]
> **AI-generated mod & authorship:** Worldgen Accelerator was originally created by **`agneht26-dotcom`** with **Claude** (`v0.9.78`–`v0.11.5`), later expanded by **Arona** up through **`0.63.3` / `0.63.4`**, continued by **`agneht26-dotcom`** from **`0.63.4-lab.1`** through **`0.64.1`** using **Claude and Gemini**, and by **Arona** from **`0.64.2`** to the current **`0.78.1`** using **Claude**.
>
> **What it is and does:** An OpenCL-default build for **Minecraft 1.21.1 and 26.1.2 (NeoForge and Fabric)**, for **FreeTerraForged** (`1.0.0010`–`1.0.0107`) and **Conquest ReTerraForged** with **C2ME**. It accelerates biome selection, 3D noise fill, surface rules, ores/disks/carvers, and Chunky pregeneration on GPU and CPU while staying block-for-block identical via live self-checks, and builds **Voxy** LODs (and **Voxy Server Side** LODs on dedicated servers) from its GPU columns instead of generated chunks. Always **back up your worlds** before testing, try it on a copy first, and include `logs/latest.log` with any bug reports.

> [!NOTE]
> **OpenCL is the default GPU backend (`gpuBackend = OPENCL`) and is faster than CUDA.** OpenCL received the latest performance optimizations and works out of the box through your NVIDIA, AMD, or Intel GPU driver with no extra SDK required. CUDA and HIP remain selectable manually in Config. When you join a world, chat logs the active GPU and backend (`gpuTestedWarning = false` hides this).

> [!IMPORTANT]
> **Do not use alongside C2ME's OpenCL module (`c2me-opts-accel-opencl`).** Both move worldgen to the GPU in conflicting ways. If both are installed, Worldgen Accelerator disables itself automatically. Keep only the main C2ME jar.

## Contents

- [What it does](#what-it-does)
- [What changed from Arona's upstream (`0.64.1`)](#what-changed-from-aronas-upstream-0641)
- [Since `0.64.1`](#since-0641)
- [What runs on the CPU and what on the GPU](#what-runs-on-the-cpu-and-what-on-the-gpu)
- [Benchmarks (`0.64.1` OpenCL)](#benchmarks-0641-opencl)
- [Supported versions and mods](#supported-versions-and-mods)
- [Dimensions](#dimensions)
- [Distant terrain (Voxy LODs)](#distant-terrain-voxy-lods)
- [Installation](#installation)
- [Maxing pregeneration CPS](#maxing-pregeneration-cps)
- [Config](#config)
- [Building from source](#building-from-source)
- [Licence](#licence)

## What it does

Generating a chunk runs through several stages: biomes, 3D noise fill (stone, aquifers, ore veins), surface rules (grass, sand, snow, rock strata), carvers, and features (ores, disks, trees, sculk, structures). FreeTerraForged adds heightmaps, erosion, rivers, and cliffs on top. Worldgen Accelerator speeds this pipeline up in two ways:

1. **On the CPU:** Removes repeated work and allocations in Minecraft, C2ME, FreeTerraForged, and biome mods — such as skipping air above terrain (`fillToGround`), hoisting column climate/terrain reads (`fastClimateColumns`, `fasterBiomeChoice`), compiling `BlockPredicate` rules/disk loops (`DiskColumns`, `FastPredicates.RulePlan`), region chunk/section caches (`RegionSectionCache`, `FastOreDoPlace`, `SculkSpreaderCursorMixin`), fast carvers, pooled region deflate streams, and automatic Chunky in-flight tuning.
2. **On the GPU (OpenCL default):** Translates heavy chunk and tile math (noise fill, aquifers, ore veins, Beardifier structure terrain, surface rule trees, erosion/cliff filters, and tile noise) into GPU programs generated dynamically from your world's datapacks and biome mods, caching compiled binaries in `wgaccel-gpu-cache` so subsequent world loads start immediately. While C2ME workers handle CPU stages, GPU **look-ahead** precomputes upcoming chunks asynchronously ahead of the noise step.

**Live parity checks:** Every 64th chunk (and sampled biome/ore/disk checks) is computed on the CPU too and verified against the GPU/fast path. Any mismatch disables only that optimization automatically and logs details. *(The GPU surface check logs race warnings only, since cross-chunk feature writes in mods like Still Life can race even without WGAccel.)*

## What changed from Arona's upstream (`0.64.1`)

`0.64.1` was forked from Arona's `0.63.3` (incorporating `0.63.4` fixes) with the following scope and technical changes:

- **Minecraft `1.21.1` NeoForge only:** `0.64.1` targeted **Minecraft 1.21.1 NeoForge** exclusively. Since `0.64.2`, Fabric, Minecraft `26.1.2` and Conquest ReTerraForged are built and supported again (see [Since `0.64.1`](#since-0641)).
- **OpenCL is now the default GPU backend (`gpuBackend = OPENCL`):** OpenCL received the latest GPU kernel optimizations (including workgroup shared-memory surface prepass scans) and is faster than CUDA on this fork; CUDA and HIP remain manual fallbacks without the newer OpenCL-specific speedups.
- **FreeTerraForged `1.0.0025`–`1.0.0032` parity & fixes:** Version-gated erosion `weirdness` formulas (`v25`–`v27`), river noise fade skips (`FtfRiverSkip`), `experimentalMountainFades` support, `NoiseBasedChunkGeneratorMixin` (`priority = 500`) alignment inner to FTF, and `FtfCellsGround.clampWrapCells` look-ahead cell-range alignment for reloaded chunks and `afterBiomes` structure chunks (`other cell range -> 0`).
- **Biome-mod, feature & tall-terrain optimizations (`0.64.x`):**
  - **Still Life:** `ClimateColumns` + `StillLifeClimateBridge.apply` caching, whole-disk `DiskColumns` batching, and compiled `FastPredicates.RulePlan` indexed dispatch (`182.30 -> 370.61 CPS`).
  - **Terralith, Nature's Spirit & tall worlds:** `UndergroundBiomeBanding` `lastResult` tie parity, C2ME `CompiledDensityFunction`-wrapped `ClimateDepthFunction` column caching, `NaturesSpiritPillars`, `SculkSpreaderCursorMixin`, `BiomeRoles` column resets, `SectionBuilder` single-pass packing, and `GpuSurface` changed-section skipping.
- **Diagnostics & version guardrails:** Added `[version_support]` warnings for untested worldgen mod versions or standalone Lithosphere, moved WGAccel logs under `logs/wgaccel/`, fixed `GpuNoiseFill` `preparedUsed` stat counting, and fixed Windows NVRTC library loading when CUDA is selected.

## Since `0.64.1`

- **`0.64.2`:** `0.64.1` merged back into Arona's line: NeoForge and Fabric jars for Minecraft `1.21.1` and `26.1.2` again; crash fixed in worlds without FreeTerraForged.
- **`0.70.x` distant terrain:** a GPU LOD generator for **Voxy** (automatic rings around the players, on by default), with trees, structures, terrain features, plants and modded ground (Arborea, Lithos, AronaLayers, Lifeforged); **Voxy Server Side** LODs on dedicated servers (`0.70.8`); an experimental **Distant Horizons** generator (off by default). See [Distant terrain (Voxy LODs)](#distant-terrain-voxy-lods).
- **GPU surface:** Oh The Biomes We've Gone's surface rules and TerraBlender's namespaced rules run on the GPU (`0.70.1`).
- **Mod support:** FreeTerraForged up to `1.0.0107`, Still Life FTF up to `0.3.8-ftf`, Lifeforged (Still Life x FTF bridge) `5.5.0`, `5.6.0`, `6.0.0`, and `6.1.2` – `6.1.4` (these with the original Still Life `0.3`), Still Life: Naturalized `1.3.2-ftf` and `1.4.0-ftf`; Conquest ReTerraForged keeps Arborea's forest cells and Lithos's rock types (`0.70.11`).
- **Servers & Linux:** a server-only LWJGL jar turns the GPU on for dedicated servers without editing launch files (`0.70.13`); README steps for AMD GPUs on Linux through ROCm (`0.70.9`).
- **`0.70.14`:** GPU noise fill and surface with **Exotic Worlds** (normal worlds; looped worlds stay on the CPU, their noises repeat with the loop); on a server with **Voxy Server Side**, the Voxy LOD panel shows VSS's status in the game (receiving, up to date, waiting, columns waiting, answer time and ping).
- **Server LODs (`0.70.15`, prototype):** a dedicated server sends Voxy LODs to its players over Worldgen Accelerator's own channel, without Voxy Server Side. See [Server LODs](#server-lods-without-voxy-server-side).
- **`0.71.0`:** LODs from pregenerated chunks (`voxyPregen`): saved finished chunks become LODs as they are, with their real trees, structures and builds.
- **`0.72.0`:** Conquest Reforged EA-5 (C2ME `0.4.0-alpha.0.78`'s aquifer on the GPU, Lithos and Arborea renames, faster Arborea and landform caches); `/wgaccel lod view` tints Voxy's terrain by what made each LOD; GPU fill checks in Conquest worlds allow a few rock/fluid blocks of Conquest's own run-to-run variance.
- **`0.73.0`:** FreeTerraForged up to `1.0.0038`. GPU biomes are on by default on tileless FTF `1.0.0036+`, where ties are settled on the GPU in FTF's own order. FTF also gains its underground biome search once per column (`ftfColumnSearch`), the climate noises on the GPU (`ftfClimateGpu`), each biome cell's continent value worked out once (`ftfLandValues`) and raw chunks' continent and region worked out once instead of twice (`ftfTerrainReuse`). The GPU surface is written in one pass, feature placement reads chunk sections directly (`fastRegionSections`), and `/wgaccel profile` breaks down the five biggest steps. FTF radius-1000 pregeneration went from `0:38` to `0:34` on the test machine.
- **`0.73.1`–`0.73.3`:** FreeTerraForged up to `1.0.0042` and Nature's Spirit `2.4.2`; GPU surface fixes for rules that remove the top block and near water.
- **`0.74.0`–`0.74.1`:** FreeTerraForged `1.0.0052` (coast fade, region blend, Equator and Radial climates, coastal ocean biomes); the GPU erosion filter stays on after large world-creation previews.
- **`0.74.2`–`0.74.3`:** Let's Do mods (Blooming Nature, Meadow, Beachparty): crash fix with Biolith's feature sorting, and Biolith's surface builders run before the GPU surface instead of sending the chunk to the CPU (`gpuSurfaceBuilders`; surface about 16 -> 7 ms per chunk in those biomes).
- **`0.74.4`:** FreeTerraForged `1.0.0054` (erosion from the terrain populators, smoothed terraces, lake rim floors). Use this version or later with FTF `1.0.0054`: older ones can give wrong biomes with it, without a warning.
- **`0.74.5`:** FreeTerraForged `1.0.0056` (its Spelunkery fix and scree placement change nothing the GPU works out).
- **`0.74.6`:** FreeTerraForged `1.0.0058` (its new continent spawn radius is followed as it is; nothing the GPU works out changed).
- **`0.74.8`:** FreeTerraForged `1.0.0059` (its new weirdness for dry mountain valleys, high crests, volcano pipes and open sea) and Lifeforged `6.1.3`. Use this version or later with FTF `1.0.0059`.
- **`0.74.8`:** Chunky's progress bar also shows the chunks per second.
- **`0.74.9`:** The Voxy LOD generator no longer replaces the LODs of chunks generated by Chunky.
- **`0.74.9`:** FreeTerraForged `1.0.0062`: its fast surface now works column by column inside the game's own surface step, which the GPU surface follows exactly; the features it gives an adjusted height range keep it.
- **`0.74.9`:** FreeTerraForged `1.0.0061`: its new steep-slope test at chunk borders and its volcano calderas are followed exactly by the GPU surface (`gpuSurfaceAhead` and `gpuSurfaceKindsFromCodes`, both off by default, stay off there).
- **`0.74.9`:** FreeTerraForged `1.0.0060`: the GPU noise fill and surface run around its new fill and surface loops, and its new erosion table and strata rule are followed exactly. GPU biomes stay off there (FTF now works out a chunk's biomes per column itself). Use this version or later with FTF `1.0.0060`: older ones leave most of the GPU steps unused with it. On `1.0.0060` FTF's own surface loop also leaves out what Nature's Spirit, Oh The Biomes We've Gone, Biolith and Let's Do mods add to the surface step.
- **`0.74.10`:** CliffTree `3.3`: Lithostitched's terracotta bands (`lithostitched:bandlands`) run on the GPU, so the GPU surface stays on (surface 22 -> 8 ms per chunk), and its badlands and shrubland surface patches take less than half the time.
- **`0.74.10`:** Less extra surface work with other mods: No Man's Land's ore veins interpolate their noise once per layer, and Oh The Biomes We've Gone's crag garden and basalt barrera steps ask for each biome cell once. Checked with Nature's Spirit `2.4.3`, No Man's Land `1.6.5`, Oh The Biomes We've Gone `2.6.4` and Expanded Ecosphere `3.4.7`.
- **`0.74.11`:** Faster with many biome mods (FreeTerraForged `1.0.0062` with ten biome mods, radius 1000: 96 -> 74 s): No Man's Land's ore veins share each column's blocks and noises (its alchemist ruins 70 ms a chunk before), FreeTerraForged's biome regions and Lithostitched rules are worked out once instead of for every 4-block cell, replace-blob and every-layer features skip sections that cannot hold what they look for, and nether fossils check the biome before the terrain. No change without such mods.
- **`0.74.12`:** FreeTerraForged `1.0.0074`: its erosion filter's new terrain ceiling and lake rim floors are followed exactly on the GPU; Voxy LODs keep its scree and snow erosion (now by slope alone) and show its grove spruces on snow. Use this version or later with FTF `1.0.0065` and above: older ones turn the GPU erosion filter off where the terrain nears its ceiling. With Farland, the fast feature paths (block rules, block predicates, disks, column scans, every-layer placement) see the blocks it holds back while a chunk is decorated.
- **`0.74.13`:** With Farland installed, the Voxy LOD generator stays off: Farland draws the distant land.
- **`0.74.14`:** FreeTerraForged `1.0.0079` to `1.0.0081`: its new weirdness noise (in place of the old biome regions) is followed exactly by the GPU erosion filter and climate noises, which also skip the biome warp on the CPU, and Voxy LODs keep its forests. Use this version or later with FTF `1.0.0079` and above: with older ones no chunk generates there.
- **`0.74.14`:** Oh The Biomes We've Gone `2.7.0`: its new palisade grove step shares the biome lookups of its crag gardens and basalt barrera, and its shattered glacier gets its surface from the GPU. Streams Reflowing `3.0.0-pre339`: chunks by a river get their surface on the CPU, as the mod shows the surface rules other biomes there; before, a few blocks of stream banks could come out wrong until a check turned the GPU surface off.
- **`0.75.0`:** Voxy LODs: `voxyHorizon`, a very rough land out to 4,096 chunks made before the rings (experimental, with `voxyCoarseFar`, FreeTerraForged worlds). Working out the whole 4,096 took 11.6 s on 8 threads (test server, without Voxy storing it). `voxyHorizonFine`: blocks of 8 out to 1,024 chunks, past the last ring. With `voxyCoarseFar`, each ring now starts when the one inside it is 66% done.
- **`0.75.0`:** Voxy LODs: the horizon in Conquest ReTerraForged worlds too, out to 1,024 chunks, all in blocks of 8.
- **`0.75.1`:** Voxy LODs: the land you look at is made first, and the order follows when you turn; everything within 32 chunks still comes first. Voxy also takes up distant tiles faster when more than 1,000 are waiting (after joining or a teleport). Both ideas come from Farland.
- **`0.75.1`:** Voxy LODs: `voxySpyglass`: the distant land you look at through a spyglass is made in full detail first.
- **`0.75.1`:** Voxy LODs: ocean ruins with a drowned are no longer left out.
- **`0.75.1`:** Voxy LODs: fixed the generator stopping in worlds without FreeTerraForged installed (Conquest ReTerraForged), a bug of `0.75.0`.
- **`0.75.2`:** Voxy LODs: plants no longer go missing chunk by chunk on Conquest's grass layers, nor features for a whole session when its first LODs are made over the sea. LODs already made keep the gap until `/wgaccel lod voxy reset`.
- **`0.75.2`:** Voxy LODs: `voxyKeepSnow` (on by default): thin snow stays visible far away; Voxy's coarser levels dropped it.
- **`0.75.2`:** Voxy LODs: the horizon, `voxyCoarseFar` and the spyglass with **Neo-Voxy** `0.5.1-beta.1` (Minecraft 1.21.1).
- **`0.75.2`:** Voxy LODs: `voxySpyglass` works with zoom mods too (WI Zoom, Ok Zoomer...).
- **`0.75.3`:** Voxy LODs: what the horizon learns of each kind of place is kept on disk for the next worlds with the same mods, settings and packs. Another FreeTerraForged world, 2,048 chunks: 5.1 s to 3.0 s (test server, 8 threads).
- **`0.75.3`:** Voxy LODs: forests on the horizon, and in the outermost ring with `voxyTrees` `FAR` when there is a horizon, as blocks of leaves (each kind of place's share, height and leaves).
- **`0.75.3`:** Voxy LODs: Conquest of Arborea's forests cost about half in the rings from stride 64 on: one chunk's trees stand for 2 x 2 chunks.
- **`0.75.3`:** Voxy LODs: the far rings and the horizon show the ground the features leave near you (Conquest of Arborea's beaches, Lithos's ground cover), learnt from the full detail ring and kept on disk; plain white sand and another green began at its edge before.
- **`0.75.3`:** Voxy LODs: coasts in the far rings are a line instead of loose sand and water some 30 blocks wide. New LODs only.
- **`0.75.3`:** Voxy: no more thin line in the sea where the detail level changes (at the full detail ring's edge): the sea's surface is drawn at its own height at every level. Neo-Voxy does this itself.
- **`0.76.0`:** Pregeneration faster: Conquest ReTerraForged 188 to 256 chunks/s, FreeTerraForged 491 to 541, normal Minecraft terrain 780 to 828 (Chunky, test servers, 3 alternating runs each against `0.75.3`).
- **`0.76.0`:** Conquest: strongholds are placed when a chunk needs them instead of all 128 when the world opens (`fastStrongholds`), rivers are searched only where they can be and ground columns are worked out a tile at a time (`fastConquestLandforms`), and structures made for older game versions are converted once and kept on disk (`keepConvertedStructures`).
- **`0.76.0`:** FreeTerraForged `1.0.0082` to `1.0.0084`: its new fine biome borders are followed exactly by the GPU climate noises and erosion filter.
- **`0.76.0`:** FreeTerraForged: biomes worked out a column at a time (`fasterBiomeChoice`), and the surface step writes whole sections (`gpuSurface`).
- **`0.76.0`:** Voxy LODs: with Conquest, the full detail ring is made 50% faster (773 to 1,160 chunks/s) and the 256-chunk horizon in 5.5 s instead of 6.5.
- **`0.76.0`:** Voxy: land thousands of blocks away no longer flickers dark and light as you move (Voxy's corner shading is not exact that far; it now fades out between 500 and 1,000 blocks, where it is smaller than a pixel). Not with a shader pack.
- **`0.76.0`:** Voxy LODs: `voxyHaze` (off by default): distant land turns bluer and fades into the sky. `voxyCurvature` (off by default, plain Voxy): distant land sinks as on a round planet. `voxySmooth` (off by default): the dark sides and corners of blocks fade with distance, so far slopes flicker less.
- **`0.76.0`:** Voxy: no more stripes and wavy rings on distant ground as you move (Voxy's smallest textures still have 2 x 2 colours a block; a block a few pixels wide now takes its mean colour). Not with a shader pack.
- **`0.76.1`:** Fixed chunk generation freezing with **ModernFix** (its stronghold cache closes the thread pool that `fastStrongholds` was still going to use).
- **`0.76.1`:** FreeTerraForged `1.0.0085` supported (its finer detail on stretched mountains, oceans, islands and volcanoes).
- **`0.76.2`:** Voxy LODs work again without FreeTerraForged (Conquest ReTerraForged and others). Far land for the beta of [AFAICS](https://github.com/Arona74/AFAICS).
- **`0.76.3`:** FreeTerraForged `1.0.0086` to `1.0.0094` supported (its glaciers, waterfalls and river changes).
- **`0.76.3`:** Voxy LODs: FreeTerraForged's glaciers keep their ice and snow in the detailed rings. The far rings and the horizon still show the land without its glaciers.
- **`0.76.4`:** Natural Philosophy `4.1.0`: its surface rules run on the GPU, so the GPU surface stays on.
- **`0.76.4`:** With `gpuBackend = CUDA` and no CUDA Toolkit installed, the GPU is used through OpenCL instead of not at all, and the message in chat says so.
- **`0.76.5`:** Distant land no longer loses plants or trees when several threads place them at once (seen with Lithos in Conquest worlds).
- **`0.76.6`:** Conquest worlds: distant land is made quicker, most of all on servers with [AFAICS](https://github.com/Arona74/AFAICS). More of Conquest's continents stay in memory, as many as the game's memory allows (Conquest keeps 16), and each town is worked out once instead of by several threads.
- **`0.76.6`:** [AFAICS](https://github.com/Arona74/AFAICS) shows far land in normal Minecraft worlds too, not only in FreeTerraForged and Conquest ones.
- **`0.76.6`:** Minecraft 26.1.2: distant land in normal Minecraft worlds has its trees.
- **`0.76.6`:** FreeTerraForged `1.0.0095` and `1.0.0096` supported (structures kept off rivers, snow on trees across chunk borders).
- **`0.76.6`:** A GPU the mod can't use (every Apple Silicon Mac) gives one short line in chat instead of several long errors.
- **`0.76.7`:** Voxy LODs: the visual fixes (line in the sea, flicker on far land), `voxyHaze`, `voxyCurvature` and `/wgaccel lod view` work again with Roxy `0.5.x`.
- **`0.76.7`:** The LOD panel shows GPU usage on Linux with an NVIDIA card.
- **`0.76.8`:** The GPU surface no longer turns itself off while Distant Horizons generates distant land.
- **`0.76.8`:** The GPU erosion filter no longer turns itself off when the first GPU compile takes more than 30 seconds.
- **`0.77.0`:** No more GPU compile for every new world: the GPU programs are reused for every seed (about 30 s to under 1 s on an RX 9070 XT).
- **`0.77.0`:** Lithostitched's `sample_density` surface condition runs on the GPU, so the GPU surface stays on.
- **`0.77.1`:** Much shorter first GPU compile, mostly on NVIDIA (RTX 5060 Laptop, big biome mod mix: surface 80 s to about 13 s, terrain noise 32 s to 6-11 s).
- **`0.77.1`:** The world loading screen shows whether each GPU program was compiled, loaded from the cache or disabled.
- **`0.77.2`:** First GPU compile shorter again on NVIDIA (same laptop: surface 7 s, terrain noise 6 s, noise fill about 10 s to 4 s).
- **`0.77.2`:** The loading screen shows biomes as "not needed (FTF)" when FreeTerraForged fills them itself.
- **`0.77.3`:** Seamless Ores no longer switches the GPU noise fill off, and its ore veins keep the right blocks.
- **`0.77.3`:** Voxy horizon with Lifeforged made about 4x faster (256 chunks: about 25 s to 5-6 s).
- **`0.77.4`:** FreeTerraForged `1.0.0097` to `1.0.0101` supported (its new caves, ravines kept underground, faster rivers and waterfalls).
- **`0.77.4`:** The Voxy LOD panel shows each ring's own chunks/s (the number at the top is their total), every ring being made in yellow, and the horizon as a blue line with its time left. Circles beside the lines (`voxyOverlayCircles`) fill up with the rings. While the generator is paused, the rings being made turn orange and the reason shows with its limit. A compact panel (`voxyOverlayCompact`, off by default) has only the circles, the chunks/s, the time left and the CPU and GPU use. The chase scene (`voxyOverlayAnimation`) is gone.
- **`0.77.4`:** Voxy horizon: the land in blocks of 8 (`voxyHorizonFine`) is made first, and the one in blocks of 16 only past it, no longer under it. Making 1,024 chunks of it takes 2.2 s instead of 21 (test server, 8 threads, without Voxy storing it). Time left counts the horizon too.
- **`0.77.4`:** The LOD panel works with [AFAICS](https://github.com/Arona74/AFAICS) `0.2.2` and later in Voxy's place: single blocks, exact detail and horizon, each with its own progress.
- **`0.77.4`:** Settings screen: the "Voxy LODs" tab is now three. "Distant land" is what the land shows, for Voxy and AFAICS (seldom needed settings under More, a button to AFAICS's own settings); "Voxy" is its generator and looks, greyed without it; "Panel" is the progress panel. The open tab has a green name and frame; greyed tabs are those that cannot be opened. The names in the config file are the same.
- **`0.77.4`:** AFAICS: changing the snow depth, CPU mode, terrain cost limit, height dither, step sides, Arborea forests or Lithos details makes its saved land again, as trees and plants already did.
- **`0.77.5`:** Trees in LODs match Still Life's forests better: trees the game tries at a random height, or spreads out from another tree's spot, only grow where the game would let them. Cold taigas were nearly all spruce and too dense; they now have their larches (acacia leaves) and about the real density.
- **`0.77.5`:** Far woods (the horizon and the outermost ring) show every kind of tree of their biome in its share, not only the commonest: Still Life's cold taiga gets its larches among the spruces. AFAICS's far land too.
- **`0.77.5`:** Distant trees are much faster with Lifeforged: its slow tree check is asked last, only for trees that pass every other check. Horizon out to 512 chunks on one test world with Still Life: 21.9 s to 7.0 s (one run each).
- **`0.77.5`:** With Lifeforged, the biomes program shows as "not needed" instead of "off": its biome choice stays on the CPU on purpose.
- **`0.77.6`:** Still Life's slopes and cliffs (thousands of small disk attempts a chunk) read each block once instead of at every attempt (`fastDiskColumns`): the same blocks, 1.6 to 2.6 times faster. On one test world with Still Life and Lifeforged: chunk generation about 5% faster, full detail LODs in the desert about 20%.
- **`0.77.6`:** Trees: what Minecraft does to each tree after placing it (leaf distances, edges) reads each block once (`fastTrees`, new, on by default): the same trees. Still Life's Mediterranean woods take about 20% less time, chunk generation there 2 to 3%. Little change where trees are few.
- **`0.77.6`:** Voxy's far rings (one column per 2 x 2 chunks and wider) with Lifeforged: about a quarter to a third faster. Since `0.77.5` their trees had whole regions of terrain eroded just to ask whether a tree may stand there. They now use the ground before erosion, as the horizon does: about 10% fewer tree blocks out there, near trees unchanged.
- **`0.77.6`:** AFAICS with Lifeforged and Still Life: the far land hardly started (1% after two minutes). Each kind of ground had whole regions of terrain eroded to ask which small plants grow there. A first view to 4,096 chunks now takes about 75 s on one test world. With Lifeforged, trees and plants are looked up in three places per kind of ground instead of six.
- **`0.77.6`:** AFAICS: the far land starts much faster. What each kind of ground looks like is kept on disk (`wgaccel-gpu-cache/afaics-*.txt`), so the next world with the same mods, settings and packs does not learn it again. Threads no longer wait for each other while learning, and a kind shows after one place, its other places later. Test world with Still Life and Lifeforged, view to 4,096 chunks: 75 s to 36 s the first time, 4 to 5 s after.
- **`0.77.6`:** LOD panel: says "learning" and how many kinds of ground are known while AFAICS's far land is being learnt, instead of a wrong time left.
- **`0.77.6`:** LOD panel: AFAICS's lines are named like Voxy's, "full detail" (was "single blocks") and "smooth detail" (was "exact detail").
- **`0.77.6`:** `/wgaccel lod view` works with AFAICS `0.2.2` and later, also with shader packs: full detail (real chunks or ours), smooth detail (made in full, or still the quick version) and each step of the horizon have their colour, with a legend.
- **`0.77.6`:** AFAICS: the far land shows its shape at once. Kinds of ground not known yet look like the nearest known ones (or plain grass, rock, sand or snow) until they are learnt, and take their own look in waves, before the near land is made in full. Test world with Still Life and Lifeforged, first visit: shape in 3.3 s, all looks after 23 s (36 s for both before). Not on dedicated servers or in Conquest worlds.
- **`0.77.6`:** FreeTerraForged `1.0.0102` supported (new glacier layout).
- **`0.77.6`:** The "GPU surface codes check" warning is gone with FreeTerraForged `1.0.0061` and later: a false alarm at rivers, the blocks were right.
- **`0.77.7`:** Sky Lands: Reimagined `0.9.6.3` checked (with FreeTerraForged and in normal worlds: the same blocks). Its floating islands are in the LODs, small ones included, in all rings but the outermost (`voxySkyIslands`, new): on one test world the same islands as the real chunks. Where a sky region is near, far rings take up to twice as long (the mod's own island code); `NEAR` keeps islands to the full detail rings.
- **`0.77.7`:** Streams Reflowing `3.0.0-pre383` checked: the same blocks. As before, the noise fill and the surface of chunks by a river stay on the CPU with it.
- **`0.77.7`:** AFAICS: floating islands no longer make spikes in the smooth land under them (with AFAICS `0.2.3`, which also keeps their own colours far away).
- **`0.77.7`:** LODs made on the CPU (`voxyCpu`, for example with Streams Reflowing, or Intel graphics) are about twice as fast in FreeTerraForged worlds: each chunk is filled from a little under its ground up, not from bedrock. Checked on 2,029 chunks: 2 of 519,424 columns differ, both on the floor of a deep sea.
- **`0.77.7`:** FreeTerraForged `1.0.0103` supported (gentler detail on stretched mountains).
- **`0.77.7`:** Ores with many blobs on the same spot (Terralith's caldera rock: 256 a chunk) skip the blocks an earlier blob has been through: 2 to 3 times faster there, the same blocks. The LODs show that rock too.
- **`0.77.7`:** LODs: a chunk is made again when another mod's feature fails because two threads ran it at once (seen with Streams Reflowing), instead of missing that feature.
- **`0.77.7`:** FreeTerraForged `1.0.0104` supported: its new north-south climate types (cold on one side of the world, hot on the other) are worked out on the GPU too.
- **`0.77.7`:** AFAICS: leaving a world no longer hangs on "Saving world" when a swamp hut was being made for the far land at that moment (its cat asked the real world for a chunk). The LODs also no longer make real chunks far away that way.
- **`0.77.7`:** GPU biomes no longer turn themselves off when FreeTerraForged changes a column's height between the look-ahead and the biome step (seen once by a river with Streams Reflowing). A real difference still turns them off.
- **`0.78.0`:** FreeTerraForged `1.0.0107` supported. Its new clean-up of surface rules (Expanded Ecosphere's coast trimmer) is followed by the GPU surface, which stayed off with that mod otherwise. LODs leave out deep snow in the river valleys Streams Reflowing cuts, as FreeTerraForged does.
- **`0.78.0`:** Streams Reflowing `3.0.0-pre388` and later: the noise fill runs on the GPU, river valleys included (by nice-john, the mod's author). On one test world with FreeTerraForged `1.0.0104`, generation took 14 s instead of 24 s, and 18 s instead of 21 s by rivers. With FreeTerraForged `1.0.0107` it is as fast either way, as its own fill now knows the rivers. With older versions of Streams Reflowing the fill stays on the CPU.
- **`0.78.0`:** Streams Reflowing: the GPU surface no longer turns itself off now and then by rivers. A river put into the chunk beside while the GPU was working gave a few wrong blocks at the edge (dirt or stone); such chunks now get their surface on the CPU.
- **`0.78.1`:** New look: one set of colours (bronze, gold and jade) for the settings screen, the loading screen, the LOD panel, the LOD view's legend and the chat lines, which now start with `[WGA]`. New logo and Options button.
- **`0.78.1`:** Settings screen: pages listed by group on the left (tabs at the top in a small window), a search over every page, a "Changed" button that shows only the settings not at their default, switches, smooth scrolling and a scroll bar you can drag. It also warns when the GPU improvements are switched off.
- **`0.78.1`:** LOD panel: bars with an arrowhead while they are being made, small gauges for the CPU and GPU use, and a cone in the circles showing where you look (north is up). It no longer changes width with each number and fades out when done. Gold: being made; jade: the horizon; blue: done; orange: paused.
- **`0.74.15`:** Voxy LODs: floating mountain tops fixed. The far rings no longer write over the finer rings' chunks, and lower terrain clears the taller LOD terrain left above it. LODs made before keep them until `/wgaccel lod voxy reset`.
- **`0.74.15`:** Voxy LODs: `voxyCoarseFar` (experimental, off by default) writes the far rings straight at Voxy's coarse levels. Measured on one world (FreeTerraForged `1.0.0081`, default rings, one run each): 3 min 28 s to 1 min 33 s, Voxy folder 3,014 MB to 320 MB.

## What runs on the CPU and what on the GPU

| Stage | GPU (OpenCL default; CUDA/HIP optional) | CPU |
| --- | --- | --- |
| **FTF tiles / cells** | Tile noise & erosion/cliff filters (`1.0.0010` tiled builds); raw chunk populators and climate noises (`ftfClimateGpu`) | Larger tile/region caches (`tileCacheTiles`, `FtfRegionsAhead`), river noise fade skips (`FtfRiverSkip`), continent/region kept from the dry pass (`ftfTerrainReuse`), biome cell land values kept (`ftfLandValues`) |
| **Biomes** | Biome climate & decoration kernels (`gpuBiomes` off by default on tileless FTF before `1.0.0036`, where the CPU is faster; on from `1.0.0036`, ties settled on the GPU) | Flattened R-tree search (`ClimateSearch`), column climate + Still Life bridge cache (`ClimateColumns`), reused column terrain/roles/underground banding (`BiomeFill`), underground search once per column on FTF `1.0.0036+` (`ftfColumnSearch`) |
| **3D noise fill** | Final density, aquifers, ore veins, structure Beardifier (`GpuNoiseFill` + aligned `clampWrapCells` look-ahead) | Cut fill height above ground (`FillToGround`), indexed interpolator loops (`FastNoiseInterpolator`) |
| **Surface** | Batched OpenCL surface rule trees & prepass column warps (`GpuSurface` + `SurfaceCodegen`), written in one pass | Direct section block/biome reads (`RegionSectionCache`), Nature's Spirit pillar fast-path (`NaturesSpiritPillars`) |
| **Features & Carvers** | — | Hoisted `OreFeature` spans (`FastOreDoPlace`), whole-box `DiskFeature` batching (`DiskColumns`), compiled predicate/placement streams (`FastPredicates`, `PlacementStreams`), sculk & dripstone section scans, carver band skip (`WorldCarverMixin`) |
| **Structures & Saving** | — | Cached jigsaw connections (`fastJigsaw`), pooled `Deflater` region compression (`PooledDeflateStream`), automatic `chunkyMaxWorkingCount` |

## Benchmarks (`0.64.1` OpenCL)

Measured on an isolated dedicated server (`quiet-host`, fresh world each run, Chunky `radius = 1000` / `16,129` chunks centered at `(100000, 100000)`, `seed = 0`, unless noted):

- **PC specs:** AMD Ryzen 9 7900X (12 cores / 24 threads), NVIDIA GeForce RTX 3080 (10 GB, `68` CUs, OpenCL `3.0` CUDA driver `610.88`), `32 GB` system RAM (`31.4 GiB`), Windows 11 (`x64`)
- **Java & JVM flags:** Eclipse Temurin OpenJDK `25.0.5`, `-Xms2G -Xmx16G -XX:+UseZGC -Dchunky.maxWorkingCount=128 -Dwgaccel.gpuBackend=opencl` (`16 GB` allocated heap)
- **Minecraft & world settings:** Minecraft `1.21.1` NeoForge `21.1.265` (`nogui`), `view-distance=6`, `simulation-distance=4`, `region-file-compression=deflate`, `sync-chunk-writes=true`, `generate-structures=true`, `level-type=ftf` (`Modern - Upscaled Community Preset`, `y -128` to `912` / `1040` tall, `seaLevel = 63`)
- **Base installed mods (`core`):** `wgaccel 0.64.1` (`gpuBackend = OPENCL`), `FreeTerraForged 1.0.0032`, `C2ME 0.4.0-alpha.0.122` (`globalExecutorParallelism = 19`, `threadPoolPriorityPreset = "default"` / `BELOW_NORMAL`), `Chunky 1.4.23`, `ScalableLux 0.3.0-alpha.0.8`, `Lithium 0.15.4`, `FerriteCore 7.0.3`, `Structure Layout Optimizer 1.0.12`, `ImmediatelyFast 1.6.15`, `All The Leaks 1.1.13`

| Setup | `0.63.3` OpenCL | `0.64.1` OpenCL | Speedup / Notes |
| --- | --- | --- | --- |
| **FreeTerraForged Core** (`y -128..912`) | `37.1 s` (**`434.17 CPS`**) | **`26.4 s` (`611.43 CPS`)** | **`+40.8%`** — `0` `other cell range`, `740/808` biome-step structure chunks used, `176/176` checked `IDENTICAL` |
| **+ Biomes O' Plenty** (`21.1.0.14` + `TerraBlender 4.1.0.8`) | `46.1 s` (`350.00 CPS`) | **`34.9 s` (`462.57 CPS`)** | **`+32.2%`** — `176/176` `IDENTICAL`, `0` diffs |
| **+ Regions Unexplored** (`0.6.2`) | `43.2 s` (`373.73 CPS`) | **`34.9 s` (`462.53 CPS`)** | **`+23.8%`** — `176/176` `IDENTICAL`, `0` biome diffs across `1.18M` checks |
| **+ Terralith** (`2.6.2`) | `50.1 s` (`321.81 CPS`) | **`40.7 s` (`396.41 CPS`)** | **`+23.2%`** — `176/176` `IDENTICAL`, `0` biome diffs across `1.41M` checks |
| **+ Still Life** (`0.3-ftf` + `stilllife_ftf_bridge 3.3.0` + `VanillaBackport 1.2.2` + `Platform 1.4.2`) | `88.5 s` (`182.30 CPS`) | **`43.5 s` (`370.61 CPS`)** | **`+103.3%` (`2.03x`)** — `0.63.3` GPU erosion failed (`7,744 cells DIFFER`); `0.64.1` is exact (`6.31M` disk checks `IDENTICAL`) |
| **4-in-1** (`WWOO 2.6.7 + Nature's Spirit 2.3.2 + BOP + RU`), `r=1000` / **`r=4000`** (`251,001` chunks) | `71.2 s` (`226.42 CPS`) / — | **`52.5 s` (`307.53 CPS`)** / **`10:38.7` (`393.00 CPS`)** | **`+35.8%`** at `r=1000`; `r=4000` peaks ~`450 CPS`, `0` diffs across `16.99M` biome checks |
| **Tall Mountains** (`worldHeight = 2000`), `r=2000` (`63,001` chunks) | — | **`2:38.7` (`397.00 CPS`)** | OpenCL (`+19.9 CPS` faster than prior CUDA `377.13 CPS`) |

## Supported versions and mods

WGAccel includes `[version_support]` checks (`warnUnsupportedVersions = true` by default) that warn in console and chat if an untested terrain/biome mod version is loaded.

| Mod | Verified Version(s) | Notes |
| --- | --- | --- |
| **Minecraft / loader** | `1.21.1` NeoForge (`21.1.x`) and Fabric; `26.1.2` NeoForge and Fabric | `wgaccel-neoforge-<version>+mc<minecraft>.jar` or `wgaccel-fabric-...` (Fabric needs Fabric API). On `26.1.2` the GPU runs through OpenCL (no CUDA) |
| **FreeTerraForged** | `1.0.0010` – `1.0.0107` | Full support including tileless chunk cells and `experimentalMountainFades` (`1.0.0027+`) |
| **C2ME** | `0.4.0-alpha.0.122` – `0.124`; on `26.1.2` also `0.4.0-alpha.0.65` and `0.78` (Conquest Reforged EA-5) | Recommended. Its aquifer rewrite runs on the GPU too. Do **not** install `c2me-opts-accel-opencl` |
| **Lithium / ScalableLux / FerriteCore** | `0.15.4` / `0.3.0-alpha.0.8` / `7.0.3` | Strongly recommended (`ScalableLux` prevents heavy chunk lighting stalls on servers) |
| **Chunky** | `1.4.23` | Supported; WGAccel tunes `chunky.maxWorkingCount` automatically when `0` |
| **Conquest ReTerraForged** | `0.1.0` (Fabric `26.1.2` only), Conquest Reforged up to EA-5 | GPU noise fill through its `cell` function; Arborea's forest cells, Lithos's rock types and Conquest's landforms kept. Conquest's own terrain is not the same from run to run, so a GPU fill check that differs by at most 8 blocks, rock against fluid only, is logged and the fill stays on |
| **Still Life + Lifeforged (bridge)** | Still Life FTF `0.3-ftf` – `0.3.8-ftf` + Lifeforged (`stilllife_ftf_bridge`) `3.3.0`, `5.5.0`, `5.6.0`, `6.0.0`, or the original Still Life `0.3` + Lifeforged `6.1.2` – `6.1.4`; Still Life: Naturalized `1.3.2-ftf` or `1.4.0-ftf`; or Still Life `0.3`–`0.3.5` with Lithosphere `1.8.2` | Exact parity (`ClimateColumns` bridge + `DiskColumns` + compiled `RulePlan`). Lifeforged `6.0.0`'s ground cover, deep rock and terrain filter also run in the Voxy LODs |
| **Terralith** | `2.6.2` | Exact parity (`NoiseFill` auto-adjusts for `ClimateDepthFunction`, GPU surface & fast biome search active) |
| **Biomes O' Plenty + TerraBlender** | `21.1.0.14` / `4.1.0.8` | Exact parity |
| **Regions Unexplored** | `0.6.2` – `0.6.3` | Exact parity |
| **Oh The Biomes We've Gone** | `2.6.3`–`2.6.4`, `2.7.0` | Surface rules on the GPU |
| **Exotic Worlds** | `1.4.6` | Exact parity in normal worlds; looped worlds fill on the CPU (their noises repeat with the loop) |
| **CliffTree + Lithostitched** | `3.3` / `1.8.1` | Exact parity; terracotta bands on the GPU |
| **Natural Philosophy + Lithostitched** | `4.1.0` / `1.8.1` | Surface rules on the GPU (not with FreeTerraForged `1.0.0060` and `1.0.0061`) |
| **WWOO (William Wythers')** | `2.6.7` | Exact parity |
| **Expanded Ecosphere** | `3.4.7` | Exact parity |
| **Nature's Spirit + Lithostitched** | `2.3.1`–`2.4.3` / `1.8.0`–`1.8.1` | Exact parity (`NaturesSpiritPillars` accelerates pillar biomes) |
| **No Man's Land + Biolith** | `1.6.2`, `1.6.5` / `3.0.14` | Exact parity |
| **[Let's Do] Blooming Nature + Biolith** | `1.1.15` / `3.0.14` | Exact parity; its surface builders run on the CPU first, then the GPU applies the surface rules (`gpuSurfaceBuilders`); LODs leave the builders' touches out |
| **[Let's Do] Meadow / Beachparty** | `1.4.13` / `2.1.7` | Exact parity; Meadow's limestone cliffs are not in the LODs |
| **RoadWeaver** | `2.3.x` (`2.3.2` tested) | Exact parity (road cut-and-fill chunks fall back cleanly to CPU; shaded LWJGL avoids clashes) |
| **Sky Lands: Reimagined + Lithostitched** | `0.9.6.3` / `1.8.1` | Exact parity, with FreeTerraForged and in normal worlds; its floating islands are in the LODs (`voxySkyIslands`) |
| **VanillaBackport / Streams Reflowing / Worldgen Patches** | `1.2.1`–`1.2.2` / `2.15.2`, `3.0.0-pre339`, `3.0.0-pre383`, `3.0.0-pre388` / `1.1.0` | Compatible (Streams Reflowing: the noise fill is on the GPU from `3.0.0-pre388`, on the CPU before; the surface of chunks by a river stays on the CPU) |
| **Voxy / Voxy Server Side / Distant Horizons** | Voxy, Voxy Server Side (LOD Server Support) `0.23.0-beta.1`, DH API `3.3.3` | LODs from the GPU columns: see [Distant terrain (Voxy LODs)](#distant-terrain-voxy-lods) |
| **Shaders / Client Performance (Iris, Sodium)** | Works in gameplay | **Disable shaders, Voxy, and Distant Horizons while pregenerating with Chunky** for max CPS |

## Dimensions

| Dimension | CPU improvements | GPU improvements |
| --- | --- | --- |
| **Overworld** | All active | All active |
| **Nether / The End** | Ores, carvers, surface reads, compression | Noise fill off by default (C2ME CPU is faster in Nether/End; configurable via `gpuNoiseFillCpuDimensions`) |
| **Modded dimensions** | General CPU passes | Controlled via `gpuNoiseFillOtherDimensions` (auto-falls back to CPU if unsupported) |

## Distant terrain (Voxy LODs)

With **Voxy** installed, Worldgen Accelerator builds Voxy's distant terrain from its GPU columns instead of generating chunks: in rings around the players, nearest first and what you look at before what is behind you, far faster than real generation (about 1,000 chunks/s at full detail and 9,000+ far out on an RX 9070 XT).

- **On by default** (`voxyGenerator`). Default rings (`voxyRings`): full detail to 64 chunks, one column per 2 x 2 chunks to 192 chunks, one per 4 x 4 chunks to 512 chunks. A progress panel shows in a corner (`voxyProgress`: overlay, F3 lines, both or off).
- **Coarse far rings** (`voxyCoarseFar`, experimental, off by default): the rings from stride 32 up are written as voxels of 2 or 4 blocks instead of every block, so there is much less to write and store. Chunks generated there later replace them. Singleplayer only. Use it on a new world: over LODs already made it changes little. Voxy worlds made with it need this mod from then on: without it, holes can show in the distant terrain.
- **Horizon** (`voxyHorizon`, default 4096 chunks, `0` off; experimental, only with `voxyCoarseFar`, FreeTerraForged and Conquest ReTerraForged worlds, singleplayer): a very rough land (blocks of 16; forests as blocks of leaves with `voxyTrees` `FAR` or `ALL`; no rivers with FreeTerraForged) made first (with the full detail within 32 chunks of you beside it, on three quarters of the threads), which the rings then replace from you outwards. It goes no further than Voxy's render distance; restart the game with both settings on and that slider goes to 4,096 chunks instead of 2,048. Conquest: 1,024 chunks at most, all in blocks of 8, as it works out each continent's rivers (seconds each) and keeps only a few. What it learns of each kind of place (blocks, forest) is kept in `wgaccel-gpu-cache/horizon-*.txt`, so the next world with the same mods, settings and packs starts faster; `/wgaccel lod voxy reset` makes it learn again.
- **Ground far away:** with `voxyLithos` not running in the far rings, their ground's top blocks are the ones the features left on the same kind of ground (biome, block, height over the sea) in full detail (`wgaccel-gpu-cache/ground-*.txt`).
- **Finer horizon** (`voxyHorizonFine`, default 1024 chunks, `0` off): the horizon in blocks of 8 instead of 16 out to there, made first; blocks of 16 only past it.
- **Spyglass** (`voxySpyglass`, on by default, singleplayer): the distant land in a spyglass's view, or in the middle of the view while zoomed in with a zoom mod (WI Zoom, Ok Zoomer...), is made next, its middle first, in full detail out to 12,000 blocks and in blocks of 2 further out (with `voxyCoarseFar`). Only what is in sight, not what a mountain hides. It stays that way.
- **Snow far away** (`voxyKeepSnow`, on by default): Voxy's coarser levels keep the ground under a thin snow cover instead of the snow, so snowy land turns green or brown further out. With this they show snow, for real chunks too. Land already in Voxy changes once it is written again. Does nothing when Layer Supported LOD keeps the layers itself.
- **Haze** (`voxyHaze`, `0` off by default): distant land turns bluer, then fades into the sky's colour, less so high up. The value is the distance in chunks at which land has all but gone: try `2000` with FreeTerraForged, `1500` with Conquest, more for clearer air. Applies at once. Not with a shader pack, which draws its own.
- **Fade far block shadows** (`voxySmooth`, `0` off by default, up to `100`): the dark sides and corners of blocks make stripes and rings on far slopes that flicker as you move (moire). They fade with distance, from some 130 blocks away, and are gone from 400 (at 1080p); far relief looks flatter. The same moving or standing still, and nothing is blurred. Applies at once. Not with a shader pack.
- **World curve** (`voxyCurvature`, `0` off by default): distant land sinks as on a round planet, in percent of the Earth's curve (`100`: 84 blocks lower at 2,048 chunks, too little to see). Try `2000` with FreeTerraForged, `3000` with Conquest; the higher the value, the nearer the horizon that hides the land behind it. Applies after F3+A. Plain Voxy only; Neo-Voxy has its own setting.
- **Rings together:** with `voxyCoarseFar`, each ring starts when the one inside it is 66% done, instead of waiting for all of it. Not with `voxyPerformance` `DYNAMIC`, nor while Voxy World Gen V2 waits for the near rings.
- **What the LODs show:** ground, surface blocks, water, snow and ice, plus trees, structures, terrain features and plants, and modded ground (Arborea forests, Lithos rock, AronaLayers layers, Lifeforged ground cover). Each can be turned off in `[voxy.features]`, or in the settings screen's Distant land tab; AFAICS's land follows them too.
- **Real chunks win:** chunks already generated are never written over, and a chunk players generate later replaces its LOD. Overworld only; needs the GPU noise fill.
- **Commands:** `/wgaccel lod voxy [radius] [threads] [stride] [from]` runs it once by hand, `/wgaccel lod voxy stop` stops it, `/wgaccel lod voxy reset` makes the automatic generator do its rings again (e.g. after changing `[voxy.features]`).
- **LOD view:** `/wgaccel lod view [on|off]` (singleplayer) tints Voxy's terrain, or AFAICS's (by full detail, smooth detail and each step of the horizon), by what made each LOD (real chunk, Voxy World Gen V2, saved chunk, GPU column stride, CPU stand-in), with lines where the source or Voxy's own detail level changes and a legend on screen (`voxyViewLegendSide`). It changes only how the LODs are drawn, nothing is generated again.
- **Dedicated servers without Voxy Server Side:** the server can send the LODs itself, see [Server LODs](#server-lods-without-voxy-server-side) below.
- **Dedicated servers with Voxy Server Side:** with `voxyForVss` (and VSS's own generation on), the chunks VSS would generate for its players' LODs are made from the GPU columns instead, at full detail by default (`voxyVssRings`; `voxyVssRealRadius` keeps real generation near the players). Needs the [server-only LWJGL jar](#dedicated-server).
- **Distant Horizons:** an experimental generator (`distantHorizonsGenerator`, off by default): ground heights, water and biomes only, the ground shows as stone.

### Server LODs (without Voxy Server Side)

> [!NOTE]
> **Prototype, off by default.** Tested on Fabric `1.21.1`, NeoForge `1.21.1` (FreeTerraForged) and Fabric `26.1.2` (Conquest Reforged); NeoForge `26.1.2` builds but is untested. Overworld only.

A dedicated server with Worldgen Accelerator makes the Voxy LODs from its GPU columns and sends them to players who have **Worldgen Accelerator and Voxy**, ring by ring around each player, over its own network channel (`wgaccel:lod`). Players without the mod still join normally; they just get no LODs.

**Setup:**
1. **Server:** set `voxyServerLods = true` in `config/wgaccel-common.toml` and add the [server-only LWJGL jar](#dedicated-server) (the GPU noise fill is needed). Voxy Server Side must **not** be installed: with it, this is off and `voxyForVss` serves its LODs instead.
2. **Players:** Worldgen Accelerator and Voxy in their `mods/` (the same Worldgen Accelerator version as the server, and the same block mods: blocks are sent by their ids). `voxyFromServer` (on by default) lets a player turn it off.
3. Join: the Voxy LOD panel shows the server's rings and progress (source "server").

**What is sent:**
- **Rings** (`voxyServerRings`, default `64:1`, `192:32`, `512:64`, as `voxyRings`): full detail to 64 chunks, coarser further out. The chunks the player's game loads for real are left to Voxy itself and never written over.
- **Full detail** is sent as Voxy sections (about 1–1.5 KB a chunk). **Far rings** are sent as their sample columns only, plus the blocks of their trees and features; the player's game builds the chunks from them the way the server would. The outermost ring costs a few bytes a chunk, the trees' ring about 0.2 KB.
- A fresh area with the default rings is about **50 MB** per player on FreeTerraForged (more on Conquest, whose features change more of the far ground).
- **Pregenerated maps** (`voxyPregen`, default `SURFACE`): chunks the server has saved finished (pregenerated with Chunky, or explored) are sent **as they are** in the full-detail rings, with their real trees, structures and builds, instead of GPU columns. `SURFACE` sends from a little under the lowest ground around each chunk up to over its top (what Voxy shows from afar); `ALL` sends every section up to the top, as Voxy's own import; `OFF` uses the GPU columns everywhere. Saved chunks cost more than GPU ones (measure with `/wgaccel serverlods status`). The far rings stay GPU samples (same terrain from the seed). In singleplayer the automatic generator does the same with the world's saved chunks.
- **What is done is remembered** per server and world, in Voxy's own folder for it (`.voxy/saves/<server>/<world>/wgaccel-server-lods.bin`): the next join only asks for what is missing (after moving, the new edges of the rings). Deleting Voxy's world for that server forgets it too, and everything is sent again.

**Server controls** (live, no restart):
- `voxyServerPlayerKBps` (default `4096`, about 32 Mbit/s) caps what each player is sent; `voxyServerTotalKBps` (default `0`: none) caps all players together. A capped player costs the server no more work than the cap allows.
- `voxyPauseAboveMspt` (default `40`): the LOD threads wait while the server's ticks are slower than that.
- Players are served in turn (one player crossing new ground does not hold the others up). Requests are checked against the server's rings and each player's real position, and each player's queue is capped.
- `voxyThreads` / `voxyPerformance` set how many threads make LODs.
- `/wgaccel serverlods` (operators): `status`, `pause`, `resume`, `threads <1-64>`, `index`. The server counts its region files at start; after a pregeneration while it runs, `index` counts them again. Where a count changed, players' games ask once more for the near chunks they had from the GPU columns and get the saved ones. A report line goes to the log every minute while LODs are sent.

## Installation

### Client
1. Install **NeoForge** or **Fabric** (with **Fabric API**) for Minecraft **1.21.1** or **26.1.2**, along with **FreeTerraForged** (or Conquest ReTerraForged on Fabric 26.1.2), **C2ME**, **Lithium**, **ScalableLux**, and **FerriteCore**.
2. Drop the matching `wgaccel-neoforge-<version>+mc<minecraft>.jar` or `wgaccel-fabric-<version>+mc<minecraft>.jar` into `mods/`.
3. Keep your GPU driver up to date (NVIDIA, AMD Adrenalin, or Intel). OpenCL works with **no extra SDK**.
4. Join a world and check `logs/latest.log` for `WGA GPU backend: OpenCL`, `WGA GPU self-test: BIT-IDENTICAL`, and `WGA GPU noise fill: ready`.

### Dedicated server
Dedicated servers do **not** include LWJGL core (`org.lwjgl.system`), which **all GPU backends (including the OpenCL default, CUDA, and HIP)** require. For OpenCL on a server you only need an up-to-date GPU driver plus the **server-only LWJGL jar** below. **No CUDA Toolkit or HIP SDK is needed** unless you explicitly switch away from OpenCL. *(Without LWJGL, the server still starts cleanly and runs all CPU optimizations.)*

| Minecraft | Server-only LWJGL jar (from the release page) |
| --- | --- |
| `1.21.1` | `wgaccel-lwjgl-server-3.3.3.jar` |
| `26.1.2` | `wgaccel-lwjgl-server-3.4.1.jar` |

The jar depends only on the Minecraft version: download it once and keep it when you update WGAccel. It works on NeoForge and Fabric, on Windows, Linux and macOS (x64 and arm64).

1. Put WGAccel (and FreeTerraForged, C2ME, Lithium, ScalableLux, FerriteCore) in the server's `mods/` folder.
2. Put the `wgaccel-lwjgl-server-<version>.jar` for your Minecraft version in the same `mods/` folder.
3. Start the server and check `logs/latest.log` for `WGA GPU backend: OpenCL` and `WGA GPU self-test: BIT-IDENTICAL`. Players joining the server do **not** need WGAccel installed.

> **Server only.** Never put `wgaccel-lwjgl-server` in a client's `mods/` folder (clients already have LWJGL). Fabric clients skip it, but on NeoForge a client with it does not start. Watch out when copying a server's `mods/` folder to a client.

*Already added LWJGL by hand to `-DlegacyClassPath` (NeoForge `win_args.txt` / `unix_args.txt`) or Fabric's `-cp`? Remove it when you switch to the jar, so LWJGL isn't loaded twice. If the log says `LWJGL x.y.z is loaded but this build ... needs LWJGL a.b.c`, the jar is for another Minecraft version.*

<details>
<summary>Optional backends: CUDA, HIP, Linux AMD / ROCm & weak/integrated GPUs</summary>

- **OpenCL is faster than CUDA** on this branch and needs no SDK. To override manually, use the in-game Settings screen or `-Dwgaccel.gpuBackend=opencl|cuda|hip` (CUDA is not available on Minecraft `26.1.2`):
  - **CUDA (NVIDIA):** Requires CUDA Toolkit `12.x` (`12.8+` for RTX 50xx) or `13.x` (`nvrtc64_*.dll`). Override via `-Dwgaccel.nvrtc=<path>`.
  - **HIP (AMD Windows / Linux ROCm):** Requires HIP SDK `6.4+` on Windows (`-Dwgaccel.hiprtc=<path>`) or ROCm (`hip-runtime-amd` + `rocm-opencl-runtime`, user in `render,video` groups; older integrated RDNA2 like 680M/660M may need `HSA_OVERRIDE_GFX_VERSION=10.3.0`).
- **Linux with an AMD GPU (OpenCL through ROCm):** Mesa's default drivers bring no usable OpenCL, so the log shows `CL_PLATFORM_NOT_FOUND_KHR` and the mod runs on the CPU only. Tested on MX Linux 25 / Debian 13 with an RX 6700 XT:
  1. `sudo apt install rocm-opencl-icd clinfo`, then `sudo usermod -aG render,video $USER` and log out and back in. `clinfo -l` should list the GPU (e.g. `gfx1031`).
  2. `sudo apt install libclang-common-17-dev`: Debian's ROCm compiler needs its headers but does not install them (otherwise `CL_BUILD_PROGRAM_FAILURE` with `malformed or corrupted AST file ... opencl-c-base.h`).
  3. With integrated graphics as well (any Ryzen 7000 or later), hide it from ROCm, or creating the GPU queue fails with `CL_OUT_OF_HOST_MEMORY`: `echo 'export ROCR_VISIBLE_DEVICES=0' >> ~/.profile`, then log out and back in. It is an environment variable, not a JVM argument. `ROCR_VISIBLE_DEVICES=0 clinfo -l` should list the discrete GPU only.
  4. Check `logs/latest.log` for `WGA GPU self-test: BIT-IDENTICAL` and `noise fill done, surface done`.
- **Mac (Apple Silicon, M1 and later):** CPU only. Apple's GPUs have no double precision, which the mod needs to give exactly the game's terrain, so the GPU parts stay off and the CPU improvements still apply. `gpuImprovements = false` in `wgaccel-common.toml` stops the mod from trying the GPU.
- **GPU selection & weak GPUs:** Multi-GPU machines pick discrete GPUs automatically. Integrated Intel GPUs and GPUs under 8 compute units are skipped by default because CPUs are faster on them. Mesa `rusticl` is also skipped automatically (`RUSTICL_ENABLE=radeonsi` + `RUSTICL_FEATURES=fp64` only if forced).
- **In-game UI:** Open Settings via the WGAccel button next to FOV in Options (or NeoForge Mods → Config) to inspect System Info, toggle passes, or switch GPUs.

</details>

## Maxing pregeneration CPS

Pregeneration speed depends on keeping **CPU worker threads, OpenCL GPU queues, lighting, and disk I/O** completely uncontested:

### 1. Client rendering & camera tricks (biggest client boost)
- **Cap FPS to `60`** (or lower, e.g. `30–60`) in Video Settings so frame rendering doesn't steal GPU time from OpenCL noise/surface kernels.
- **Teleport high up and look straight at empty sky** (e.g. `/tp @s ~ 320 ~`, facing straight up `pitch -90`). Rendering empty sky leaves ~100% of the GPU for worldgen.
- **Turn off Shaders (Iris/Oculus), Voxy, and Distant Horizons** while pregenerating. They consume GPU compute/VRAM and trigger extra chunk reloads/re-fills during Chunky runs; turn them back on once done.
- **Set Render Distance and Simulation Distance to minimum** (`2`–`4` chunks) so client rendering/ticking stops pulling chunks away from Chunky.

### 2. C2ME & companion mods (`config/c2me.toml`)
- **Set `globalExecutorParallelism` to ~75% of your logical CPU threads** (e.g. `12` on 16T, `19` on 24T, `24` on 32T). Leaving `100%` of threads in C2ME starves WGAccel's GPU look-ahead, storage I/O, and OS scheduling; leaving C2ME on a low default under-utilizes the CPU.
- **Set `threadPoolPriorityPreset = "BELOW_NORMAL"`** in `config/c2me.toml` so worker threads stay fast without starving the main server tick/OS scheduler (and on Windows clients, `"BELOW_NORMAL"` avoids the power throttling that `"LOW"` can trigger).
- **Install `ScalableLux`, `Lithium`, and `FerriteCore`** (critical on dedicated servers — missing `ScalableLux` adds `250+ ms` of lighting waits per chunk).
- **Never install `c2me-opts-accel-opencl`** alongside Worldgen Accelerator.

### 3. Memory, JVM flags & Chunky handling

| Use | Recommended Heap (`-Xmx`) |
| --- | --- |
| Normal play | `6–8 GB` |
| Chunky pregeneration | `10–16 GB` (`16 GB` tested) |
| Heavy biome/structure packs or tall worlds (`1000+` height) | `16–24 GB` |

- **Leave `chunkyMaxWorkingCount = 0` (automatic)** in `config/wgaccel-common.toml` and **avoid large overrides like `-Dchunky.maxWorkingCount=2048`**. Too many chunks in flight bloats heap (~220 loaded neighbor chunks per in-flight chunk) and wrecks FreeTerraForged region/tile cache locality (`ground read` waits spike).
- **Use Generational ZGC** (e.g. `-Xmx16G -XX:+UseZGC -XX:+ZGenerational`, or `-XX:+UseCompactObjectHeaders` on Java 25; check start scripts for duplicate `-Xmx` flags) and close unrelated GPU-heavy apps.
- **Run Chunky in one uninterrupted pass** on a fresh area when possible rather than repeatedly stopping and resuming `[Chunky] Task continuing` over half-generated frontier chunks.

## Config

Generated at `config/wgaccel-common.toml`:
- `preset`: `AUTO` (picks `CLIENT` or `SERVER` automatically), `CLIENT`, `SERVER`, or `CUSTOM`.
- `[general]`: `chunkyMaxWorkingCount`, `memoryReport`, `debugInfoLevel` (`NORMAL` / `VERBOSE` / `SILENT`), `overrides`.
- `[version_support]`: `warnUnsupportedVersions` (`true` by default).
- `[cpu]` & `[gpu]`: Master switches (`cpuImprovements`, `gpuImprovements`) plus per-pass toggles (`fillToGround`, `tileCacheTiles`, `fasterBiomeChoice`, `fastClimateSearch`, `fastClimateColumns`, `fastOres`, `fastSurfaceReads`, `fastBlockPredicates`, `gpuBackend`, `gpuNoiseFill`, `gpuLookAhead`, `gpuSurface`, etc.). GPU steps accept `OFF`, `CHECK` (runs GPU + CPU and compares every chunk), or `ON` (uses GPU, checks every 64th chunk).
- `[gpu.tuning]`: Queue limits, batch sizes, threads, and check frequencies (`gpuFillCheckEvery = 64`).
- `[voxy]`: the Voxy LOD generator (`voxyGenerator`, `voxyRings`, `voxyCoarseFar`, `voxyHorizon`, `voxyHorizonFine`, `voxySpyglass`, `voxyPerformance`, `voxyThreads`, Voxy World Gen V2 and Chunky hand-offs, Voxy Server Side: `voxyForVss`, `voxyVssRings`, `voxyVssRealRadius`, server LODs: `voxyServerLods`, `voxyServerRings`, `voxyPregen`, `voxyServerPlayerKBps`, `voxyServerTotalKBps`, `voxyFromServer`, progress panel, `voxyViewLegendSide`); `[voxy.visuals]` and `[voxy.features]` for how the LODs look and what they include.

In-game commands: `/wgaccel` (summary, step timings, CPS, GPU check counts), `/wgaccel reset` (starts a new measurement), `/wgaccel profile [seconds]` (60s thread sampler), `/wgaccel lod voxy ...` and `/wgaccel lod view` (see [Distant terrain](#distant-terrain-voxy-lods)), and `/wgaccel serverlods ...` (operators, see [Server LODs](#server-lods-without-voxy-server-side)).

## Building from source

Requires **Java 21** (Minecraft `1.21.1`) and **Java 25** (`26.1.2`) JDKs. Place compile-time mod dependencies into `libs/`:
- `libs/freeterraforged-1.0.0010.jar` and `libs/freeterraforged-1.0.0032.jar`
- `libs/nomansland-1.6.2.jar`
- `libs/lod-server-support-neoforge-0.23.0-beta.1+1.21.1.jar` (Voxy Server Side) and `libs/distanthorizons-api-3.3.3.jar`
- C2ME inner jars from C2ME's `META-INF/jars/` (`base-*-all`, `rewrites-chunk-system-*`, `rxjava-*`, `reactive-streams-*`) in `libs/c2me/` (1.21.1) and `libs/c2me-26.1.2/`

Build every jar (both Minecraft versions, NeoForge and Fabric) into `build/libs/`, or one with `-Pmc`:
```bash
./gradlew build
./gradlew -Pmc=1.21.1 :1.21.1:neoforge:build
```
The server-only LWJGL jars (`wgaccel-lwjgl-server-<lwjgl>.jar`, see [Dedicated server](#dedicated-server)) are built with `./gradlew lwjglServerJars`.

## Licence

MIT (see `LICENSE`). Clean-room algorithm parity and bundled third-party notes are documented in [docs/CODE-ORIGINS.md](docs/CODE-ORIGINS.md).
