# A new LOD mod: design and production plan

A separate mod that replaces Voxy: distant terrain that keeps shader packs, draws fast, looks close to the real chunks and behaves like real land far away. First written 29 December 2026 from what we learnt on Voxy, Neo-Voxy, Distant Horizons (DH), Farland and wgaccel's own generator, then checked against the source of Iris, DH and Voxy and against the shader packs on this computer.

**Decided (29 December 2026):** its own mod in its own repository, and a full replacement for Voxy, not a companion. Its name is AFAICS ("as far as I can see").

**This is the first version of the plan, kept as it was.** The plan that is kept up to date, with results, is `docs/design.md` in the AFAICS repository. wgaccel's side is `gen/AfaicsLand`.

Nothing was built when this was written. **(read)** means found in the code but not run; **(to prove)** marks what the design stands or falls on.

## The short version

1. **Two kinds of land.** Voxels from the game's own chunks to about 1,000 blocks, then a smooth surface with a forest layer. Past that distance a block is smaller than a pixel, so drawing blocks only gives moire.
2. **DH's shader interface, for everything.** Every pack here that supports Voxy also supports DH, so one interface covers them all, and it lets far slopes be lit smoothly.
3. **Store what the land is made of, not its colour.** A far cell keeps shares ("60% grass, 30% stone, 10% snow"). The player's own game turns them into colours.
4. **One owner for each piece of land.** Every tile records where it came from, and a worse source never replaces a better one.
5. **It works without wgaccel,** from the chunks the player has visited. wgaccel is a generator that fills in the rest through a small public interface.

## What goes wrong today, and why

| Seen in game | Cause | Answer |
|---|---|---|
| Moire, thin lines that shimmer | Regular 1-block steps smaller than a pixel | Averages and smooth ground far away |
| Snow or thin plants gone far away | A coarse voxel keeps one block out of eight | Shares kept, not a winner |
| Visible borders between rings | Neighbouring levels with different heights and colours | Heights blended between levels, coarse levels averaged from finer ones |
| Sea higher or lower at a border | The water surface follows voxel size | Water is a separate layer with its true height |
| 16-block horizon looks like big cubes | Voxels are the only shape available | The horizon is a surface |
| Holes after teleport or rejoin | Land is taken in only when a chunk loads | A record of what is missing, asked for again; the surface lies under the voxels, so a gap shows land, not sky |

**Where blocks become smaller than a pixel** depends on the screen, so the mod works out the change-over distance:

| Screen height | 60° view | 70° | 90° |
|---|---|---|---|
| 1080 | 935 blocks | 771 | 540 |
| 1440 | 1,247 | 1,028 | 720 |
| 2160 | 1,871 | 1,542 | 1,080 |

At 4,096 chunks and 1440 lines, a pixel covers about 64 blocks. No single block can be the right choice there; only an average can.

## Shader packs

**What packs support.** This computer's Prism instances hold 171 different pack files, but many are versions of the same pack (at least 22 are Solas). Grouped by hand into 35 packs, looking at the newest version of each:

| Newest version supports | Packs |
|---|---|
| Both DH and Voxy | 14: BSL, Bliss, Bloop, Complementary Reimagined and Unbound, Eclipse, Helian, Mellow, Noble, Photon, Photon-GAMS, Revelation, Solas, Sundial Lite |
| DH only | 13 |
| Voxy only | 0 |
| Neither | 8 |

**Packs treat the two as alternatives.** With both announced, Bliss stops on purpose with an error and Photon switches its DH part off. So the mod announces DH only, and stays off with a clear message when Voxy, Neo-Voxy or DH itself is installed.

**How to stand in for DH.** Iris asks one of its own classes, `DHCompat`, for everything DH-related: distance, matrices, depth textures. That class only answers when DH is installed. The rest is open to other mods: reading the pack's `dh_terrain` and `dh_water` programs, translating them and making their framebuffers are public methods **(read)**. So we answer in that class's place and announce `DISTANT_HORIZONS`. **(to prove: this is step 1)**

- **Smooth slopes work.** The five packs checked (BSL, Complementary, Photon, Solas, Mellow) pass the slope smoothly from vertex to pixel. Iris itself only offers six directions here, so we replace the small function that fills it.
- **Both kinds of land use the same programs:** voxels send one of six directions, the surface sends its real slope.
- **Material numbers:** DH has 15 (leaves, grass, stone, snow, water, light sources...). Each block is mapped to one.
- **Near land is plainer than Voxy's.** On 1.21.1, DH's interface carries one colour per face, not the block's texture. Iris for 26.1 adds textures, and some packs use them. Between 200 and 1,000 blocks a block is about 1 to 5 pixels wide at 1440p, so this may hardly show. **(to prove: judged in step 1)**
- **Depth must run forwards** (1.0 = sky) on 1.21.1 and 26.1: packs test for exactly that. It is precise enough if the near limit is far out:

| Near limit | Error at 16,000 blocks | At 65,536 blocks |
|---|---|---|
| 16 blocks | 1 block | 16 blocks |
| 100 | 0.15 | 2.6 |
| 1,000 | 0.02 | 0.25 |

- **One adapter for each Iris generation.** `DHCompat` is identical on Iris's 1.21.1 and 26.1 branches. On the 26.3 branch this part is rewritten: Iris plugs into DH as its renderer, depth is reversed and Vulkan is possible.

**Without a shader pack** we use our own shader: block colours, the game's light, haze that fades into the sky.

**If the near land looks too plain on 1.21.1,** the fallback is to implement the interface packs offer for Voxy ourselves (they receive a texture colour per pixel). It would only serve the 14 packs above, and only six directions of light.

## How the land is stored

### Near: voxels

- Sections of 32 × 32 × 32 with a palette, at 1 block per voxel, then 2.
- Only what can be seen from outside is meshed. Closed caves are kept out of the mesh.
- Taken from chunks as they load, save or change, and from a generator.
- Partial blocks and snow layers keep their height, so Conquest's ground does not turn into full blocks.

### Far: surface tiles

A tile is a grid of cells. Each cell holds, in about 24 bytes:

- ground height: average, lowest and highest;
- up to three kinds of ground with their shares. A kind is a block and a biome, listed once per tile;
- forest: share, canopy height, kind of leaves;
- share of snow;
- water: height, depth class, ice or not;
- light given off at night.

**Why kinds and not colours:** a server has no textures, so it cannot know colours; a resource pack or season mod then changes the look without redoing any land; and packs ask for a material number, which a colour cannot give.

The player's game turns kinds into a colour for the tops and one for the sides. Colours are averaged as light, not as stored numbers, or mixed areas come out too dark.

**Levels.** Each level is 1,024 × 1,024 cells around the player (25 MB) and covers twice the distance of the one before. From 1,000 to 65,536 blocks takes six levels of 4 to 128 blocks per cell: 150 MB on the graphics card. A cell is about 4 pixels wide where its level begins and 2 where it ends.

**Tall builds, arches and floating islands** do not fit a heightfield. They are missing past the change-over at first; later, a tile can carry a few voxel pieces.

### On disk

- One store per world and dimension, one file per region: voxels near, tiles far.
- Each piece has a version, its source and the generator's settings, so a changed mod or preset only redoes what it affects.
- Far tiles are averaged from the voxels where those exist, and come from the generator elsewhere.

## How it is drawn

**Voxels**
- Meshes are built on worker threads, neighbouring faces merged, about 8 bytes a face.
- Hidden sections are skipped on the graphics card using the previous frame's depth; the rest goes out in one call per layer.

**Surface**
- One fixed grid per level, moved around the player; the graphics card reads the heights from the tiles. No mesh is built, so land appears as soon as its tile is sent.
- 512 × 512 points a level: about 2.5 million triangles for six levels. Half of that (256) would leave 16-pixel straight edges on the skyline.
- Averaging lowers mountain tops. The highest height in the cell pulls ridges back up; how much is judged in game.
- Heights and colours blend over the last part of each level.

**Where they meet**
- Game chunks to voxels: packs already fade DH land in around the game's render distance.
- Voxels to surface: the surface continues inwards under the voxels at each cell's *lowest* height, and the voxels fade out over a few chunks with a dither pattern.

**Forests:** real tree voxels near, then a second surface at canopy height with a noisy edge, then only colour and roughness.

**Water:** its own surface at its true height, solid when very far, drawn with the pack's water program.

**World curve:** the same bend in the drawing and in the culling. At Earth's size the drop is 84 blocks at 2,048 chunks and 337 at 4,096.

**Graphics cards:** OpenGL first, for 1.21.1 and 26.1.2, with no vendor extension. Newer Minecraft versions can run on Vulkan, so all graphics calls stay in one package.

## Where the land comes from

Best source first; a worse one never replaces a better one:

1. real chunks, loaded or saved;
2. land sent by a server;
3. a generator's full-detail and medium rings;
4. a generator's horizon.

**The interface for generators** has two parts:

- **sections of blocks** for the near land. wgaccel already writes its rings to an interface of its own, `LodTarget`, with Voxy as one of several users, so the new mod becomes one more;
- **surface cells** for the far land. This part is new.

**What wgaccel's horizon has to change.** Today it asks for a height every 64 blocks and a biome every 128, without rivers or erosion, and picks blocks. To feed the surface it has to:

- ask at the spacing of each level: about 5.0 million heights for six levels, against 4.2 million today, so the time should stay close to today's 11.6 s on the test server **(estimate)**;
- write kinds and shares. The "looks" it already learns per biome, height and slope supply them, and its forest shares too.

Rivers and erosion are missing from the horizon. That matters little far out and shows closer in, so the first levels take their cells from the rings' own columns.

**Travelling** is cheap for the surface: flying at 33 blocks a second needs about 17,000 new cells a second for each direction moved in, and the horizon makes around 350,000. The near voxels are what costs, as with Voxy today.

## Production plan

Each step ends with something to look at and a rule for stopping. The two riskiest questions, shaders and moire, come first because they are also the cheapest to answer.

**Where:** a new repository next to wgaccel, MIT, with the same layout (`common`, `neoforge`, `fabric`, one folder per Minecraft version). The generator interface lives there. wgaccel gets a small class that implements it, added only when the performance work in progress is committed.

**Target first:** Minecraft 1.21.1 NeoForge with FreeTerraForged, then 26.1.2 Fabric with Conquest.

### Step 1: shader test

No real land: a coloured plane 60,000 blocks wide with some smooth hills, and a field of voxel steps from 200 to 1,000 blocks away.

- Packs: Complementary Unbound, BSL, Photon; then Solas and Bliss. Also without a pack.
- **Passes if:** no shader error; the land joins the game's chunks at the right height; fog, clouds and water are correct in front of and behind it; no smearing when turning; day, sunset, night and rain look right; the voxel steps are not too plain next to real chunks.
- **If it fails:** ask the Iris developers for an interface, or try the packs' Voxy interface. If neither works, stop.

### Step 2: the far surface with real land

- Six levels, grid, blending, fed by wgaccel's horizon through the new interface. No disk, no forest layer, water as a flat colour. Nothing yet between the game's chunks and 1,000 blocks.
- **Measure** at the same spots as Voxy with today's horizon and `voxySmooth` on: how much the picture changes from frame to frame while moving, frame time, graphics memory, time until complete. A still picture is not a test for moire: earlier fixes looked better in stills and worse in motion.
- **Passes if:** the frame-to-frame change past 1,000 blocks is at most half of Voxy's, at under 1 ms a frame at 1440p on the RX 9070 XT, and it looks better to you. These are targets, not predictions.
- **If not:** stop. The surface is the reason for this mod.

### Step 3: near voxels

- Taking in real chunks, block changes, meshes, culling, store on disk. Then wgaccel's rings.
- **Passes if:** the whole picture costs no more per frame than Voxy at the same distance, a changed block shows within a second, and nothing is missing after a teleport or rejoin.
- This is the largest step, and the one where Voxy is strongest. Before starting it, we look at step 2's numbers and decide again.

### Step 4: joining it all up

- Voxels to surface without a visible line, forest layer, water and coasts, peaks, snow shares.
- Colours against pictures of the real chunks from the same place.
- **Passes if:** the change-over is hard to find in FreeTerraForged and in Conquest. It will take the most rounds in game.

### Step 5: first release

- 26.1.2 Fabric. Nether and End, resizing, changing dimension, reloading packs.
- Settings page, progress display, clear messages when Voxy or DH is installed.
- Worlds explored before the mod was installed: their saved chunks read in.
- Checks without wgaccel, without FreeTerraForged and without Iris, so that no missing mod crashes the game.
- Singleplayer; on servers, only what the player has seen.

### Step 6: servers

- Land sent by priority with a bandwidth limit, starting from wgaccel's existing channel.

### Step 7: later

- Far shadows, village lights at night, voxel pieces for tall builds, the 26.3 generation of Iris, Vulkan.

### How the work splits

After step 1, three parts only meet at the interfaces and can go on side by side: **drawing** (needs the game), **store and meshes** (testable without the game) and **land** (wgaccel, testable on a server). What sets the pace is the number of looks in game, not the writing.

## Risks

- **Iris:** standing in for DH uses Iris's internals. An Iris update can break it, so it stays in one package per Iris generation, with a clean "off" when something is missing. Asking the Iris developers for an official way is worth doing once step 1 works.
- **Matching Voxy near the player:** its culling and streaming are very good and years old. We must equal it there to replace it; the gain is further out.
- **Other mods made for Voxy** (server companions, generators, add-ons) will not work with ours. wgaccel's own features cover generation and later servers.
- **Two kinds of land** mean two code paths and a border between them. The change-over and matching colours decide whether it shows.
- **Packs' own noise:** some packs add a fine grain to DH land, which can shimmer far away. We cannot change it.
- **Conquest:** partial blocks and layers need true heights near and true averages far.

## Licences

| Project | Licence | What we may do |
|---|---|---|
| Voxy, Neo-Voxy | All rights reserved | Nothing copied. Voxel code is written from scratch, not from their source. |
| Iris | LGPL 3 | Call and hook. Copied code would keep that licence, so write our own. |
| Distant Horizons | LGPL 3 | Same as Iris. |
| Zenith Farview | All rights reserved | Nothing copied. Tried 29 December 2026: seems broken with FreeTerraForged. |
| Farland | MIT | Reuse with credit. |
| wgaccel | MIT | Ours. |
