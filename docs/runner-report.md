# How well the shared runners work (2026-12-23)

Tested on one device, the Retroid Pocket 5 (Android 13), with the gamepad. "Plays" means it was taken from the menu into the game and controlled there.
All runs were short, and nobody has listened to the sound.
The table shows launcher build 17 and porthub-4. Issues 4 and 6 to 8 are fixed in launcher build 18 and porthub-5; see the update below.

## Results

| Runner | Game | Result | Speed |
|---|---|---|---|
| GameMaker (Butterscotch, porthub-4) | Boneraiser Minions | Plays, keeps its progress | 60 fps |
| | Undertale | Plays: intro, naming, first room | 30 fps, the game's own speed |
| | Downwell | Plays: start area, walking | 60 fps |
| | VA-11 HALL-A | Title and menu work; not taken further | 30 fps |
| | Void War (demo) | **Black screen** | - |
| | MINDWAVE (demo) | **Stuck** at its first question: the pointer moves, choosing does nothing | 60 fps |
| FNA (Rotating Art launcher) | Axiom Verge | Plays, save kept (build 17) | 60 fps |
| | Salt and Sanctuary, Linux version | Stopped at once in build 16. **Plays since build 17**: first level, save written | 60 fps |
| MonoGame (Rotating Art launcher) | Cobalt Core | Plays, save kept (build 17) | 60 fps |
| | Solar 2 | Not recognised by build 16. Since build 17 it runs, but **in a corner of the screen and as a demo** | 60 fps |

**In short**

- **GameMaker:** good for older and simpler games, not yet for games made with recent GameMaker versions. Three of six play and a fourth reaches its menu.
  It only covers bytecode games: 13 of the 19 owned GameMaker games are compiled, and no runner can play those.
- **FNA:** the strongest. Both games play at full speed. What stopped Salt and Sanctuary was around the game (Steam, SDL), not the game itself.
- **MonoGame:** works, but each new game has needed something. Two games are too few to promise more.
- Speed was never the problem. Games fail at starting, on missing functions, or on the screen and input around them.

## Update, later on 2026-12-23 (launcher build 18, GameMaker runner porthub-5)

- **Solar 2 fills the screen** at 1920x1080 and at 1280x720, 60 fps. The change is for every MonoGame game in the launcher. It still runs as a demo.
- **Void War** (30 fps, its normal speed): title, New Game, and the tutorial, with the captain selected by touch and moved with the pad. No real battle yet.
- **MINDWAVE** (about 60 fps): menu, new game, the story and the first microgame of its tutorial. Its audio effects do nothing yet, and it logs
  `vertex_freeze` warnings nobody has looked into.
- **What was wrong:** functions that existed but did nothing or answered slightly wrong: asset tags, arrays that should start as zeros, collision
  functions returning plain numbers instead of handles, `string_pos_ext` one letter off, taps landing in the wrong place. The fixes are for any game.
- **Replayed on the new code:** Undertale (intro, naming), Downwell (start area, walking), Boneraiser (into the crypt), VA-11 HALL-A (language screen, intro).
  After that came one small change to asset tags and audio buses; only Void War and MINDWAVE were played again on it.
- **On the published builds:** Axiom Verge, Cobalt Core and Solar 2 reach their title or menu at 60 fps, Boneraiser its opening story and VA-11 HALL-A its language
  screen. An updated launcher replaces its old .NET patch. Celeste wasn't run.
- **Checked against other projects:** nothing newer in Butterscotch itself. YoYo Games' own HTML5 runner (Apache-2.0) is open and shows how each function
  should behave; it corrected two of our functions. No code was copied.
- **Mali (Mali-G68, Android 13), both on the 64-bit Unity player:** Enter the Gungeon's title draws correctly at 18 to 19 fps, 32 fps at a quarter of the pixels.
  Bomb Rush Cyberfunk's title runs at 30 fps, its menu and opening scenes at 60. Neither was played. A lower render resolution for Unity games would help
  weaker chips.

## More games before 0.5.0 (2026-12-24)

Owned games PortHub hadn't run before, set up in PortHub with one tap and played for a few minutes on a Retroid Pocket 5 and an AYN Thor. "Plays" means that, not a whole game.

| Game | Runner | Retroid | Thor | Notes |
|---|---|---|---|---|
| Digseum | Godot 4.2.2 | Plays, 60 fps, continues after a restart | Plays | Mouse game: a finger is the mouse |
| Nodebuster | Godot 4.2.2 | Plays, 60 fps, continues after a restart | Plays | Crashed at first: its autoload expects the first scene before the first frame. `boot.gd` now adds it in time, for all games |
| Funi Raccoon Game | Godot 4.6.3 | Plays, 60 fps | Plays | Two faults, below |
| Undertale | GameMaker (porthub-5) | Not run | Plays by touch, saves | New on-screen buttons |
| DELTARUNE (Chapters 1 to 4) | GameMaker (porthub-5) | Chapter 1 plays, 30 fps as designed | Not run | By controller; on-screen buttons tried in the menus and the intro |

- **Funi Raccoon Game, crash when a raccoon was chosen:** our own fault. `mobile.gd` kept its list of things that can be see-through in a typed array, and Godot
  crashes when a thing the game has deleted is put into one. It could have hit any 3D game made for Godot's desktop renderer.
- **Funi Raccoon Game, hang while loading:** Godot's. The game asks for 73 scenes at once and Godot's loading threads then wait for each other. PortHub now loads
  them one by one first (`loadFirst` in the recipe), which takes about as long. Only this game does it so far. Seven starts out of seven since, on both devices; before, it hung on both. Its progress being saved wasn't seen: it only saves at certain points, and none was reached. Its settings are saved.
- **Not tried: Road to Vostok.** Heavy, and made for a mouse.
- [Portify](https://github.com/Botchan-21/portify) (MIT), a set of notes for porting games, was read as a reference; no code was taken. It had nothing on these two faults. Worth
  taking up: its short start-play-save script per game with a table of results, for step 4 below.

### The second round (2026-12-25)

| Game | Runner | Retroid | Notes |
|---|---|---|---|
| Magic Archery | Godot 4.2.2 | Plays, 60 fps, saves | Mouse game: a finger is the mouse |
| A Game About Feeding A Black Hole | Godot 4.6.3 | Plays, 60 fps, saves | By touch; the menus also by controller |
| Arctic Eggs | Godot 4.2.2 | Plays by controller, about 60 fps | OpenGL: it crashes the graphics driver with Vulkan. Needs Godot Jolt. No save file seen yet; the picture on its Difficulty page covers part of the buttons |
| Ballionaire | Godot 4.2.2, C# | Plays by controller and touch, 60 fps, saves | The first C# game. A few animated Spine figures aren't shown |
| Outhold | Godot 4.6.3 | Plays by touch, 60 fps, its save is there after a restart | A level was started and a tower bought; a whole wave wasn't played |
| 12 is Better Than 6 | GameMaker | Plays by controller, 60 fps | Back in the list: it has controller support, and the player now has the font calls it needs, so its text is right. Sticks for touch |
| Risk of Rain | GameMaker | A run plays by controller and touch, 60 fps | Its menus only take a mouse, so they're tapped. Local co-op wants a keyboard. Asks for the device's screen size, which the player now gives it |
| DEADBOLT | GameMaker | Plays by controller and touch | Made for keyboard and mouse: PortHub turns the controller into both (`padKeys`) |

Boneraiser Minions, VA-11 HALL-A, Undertale and DELTARUNE were started again on the changed GameMaker player before it was published as porthub-6 (2026-12-25): each got past
its menus into the game. That is Undertale's first run on the Retroid.

**Fixed for every Godot game:**
- **Input comes right before a frame** (`beforeFrame` in `GameActivity.java`). On Android, Godot up to 4.3 takes a touch or a button also halfway through a frame, ahead of what the
  game itself sent in that frame. Digseum tells itself "a frame has passed" with such an event. If it's missed, its "Stop dreaming?" box opens empty and too tall, with its buttons
  off the screen. Seen once, on the Thor. Making the game skip that wait gives the same picture, so that is the likely cause, but the fault itself couldn't be brought about on the
  Retroid: 135 openings on the old build, 15 on the new one, all fine.
  Controller, touch and Back were tried on it in Arctic Eggs (4.2) and A Game About Feeding A Black Hole (4.6).
- **A game's own main loop script** in its pack is attached after the pack is mounted, and Sentry's classes have stand-ins that collect and send nothing. Outhold needed both.
- **A game that asks for an upright screen on phones** is kept sideways, as its desktop version is.

- **On the published porthub-6, from PortHub:** 12 is Better Than 6 from a new Set up, which also updated the player; Risk of Rain and DEADBOLT up to playing. Finishing a mission or a
  run, and what the three save by it, wasn't checked.
- **To do in the player:** let the controller be the mouse in menus and a controller in play, for games like Risk of Rain. Needs a new release of it.

- **Left out, with the reason:**
  - Nuclear Throne, Momodora, Nidhogg and Feel The Snow are compiled GameMaker games: there's nothing in them for a runner to run.
  - Out There Somewhere is an Adobe AIR (Flash) game. [Ruffle](https://github.com/ruffle-rs/ruffle) loads it on a computer and runs its code, but the game's controller add-on
    fails on every frame, and Ruffle's AIR file access does nothing yet. Not seen drawing. A Flash runner is worth a look after 0.5.0.
  - Hotline Miami's Windows version has an engine of its own.
  - Tower Wizard is encrypted. Windowkill needs Godot 4.3 and draws in several windows.

## Issues

| # | Issue | Cause | State |
|---|---|---|---|
| 1 | Salt and Sanctuary stops at start | Our stand-in for Steam lacked 38 calls of that Steamworks version | Fixed in build 17 |
| 2 | The same game then crashes | It always picks SDL3 while the launcher had set up SDL2 | Fixed in build 17 |
| 3 | MonoGame games that come as a folder aren't recognised; Steam missing for .NET games | Only games packed into one file were handled | Fixed in build 17 |
| 4 | Solar 2 draws at 800x480 in a corner | It keeps its starting window size; the game never heard about the new size | Fixed in build 18 or porthub-5 |
| 5 | Solar 2 runs as a demo | It asks Steam whether the game is owned and the stand-in says no (read from its function names, not traced) | Open, needs a decision |
| 6 | Void War: black screen | First a call to a function the runner couldn't find, then functions that did nothing (asset tags) or answered wrong | Fixed in build 18 or porthub-5 |
| 7 | MINDWAVE: can't choose | 77 functions missing, 20 of them hit before that question. It was taps landing in the wrong place, then missing functions | Fixed in build 18 or porthub-5 |
| 8 | `gamemaker_check.py` found nothing missing for Void War | Functions that do nothing counted as present | It now lists those too: 20 for Void War on the released runner. One that answers wrong still only shows in play |
| 9 | Test commands added two games twice | They named the same file by another path than PortHub does; PortHub itself doesn't | Fixed in build 17 |

## Plan

**Step 1: release what's fixed (issues 1 to 3, 9). Done 2026-12-23.** Axiom Verge and Cobalt Core were played again on the new code before it was
published as build 17. On the published build both start with their saves, and Salt and Sanctuary reaches its title. Celeste, which shares the changed Steam
stand-in, wasn't run again.

**Step 2: MonoGame screen size (4). Done, in build 18.** Find why the size isn't updated and fix it for every MonoGame game in the launcher, not for Solar 2 alone.

**Step 3: GameMaker's newer games (6 to 8). Done for these two demos, in porthub-5.** First make the checker catch what Void War needs, so it can be trusted. Then add functions in the order games
hit them: Void War's, then what MINDWAVE uses before its first question. Offer general fixes to Butterscotch's authors.
Look at Butterscotch's newest code and YoYo Games' HTML5 runner before writing a function.

**Step 4: a check that repeats itself.** One script that installs a build, starts each owned test game, and records whether it draws, reacts, saves and
restarts, its fps and its errors. Run it before every runner release, so one game's fix can't quietly break another.

**Step 5: say what to expect.** PortHub already refuses games that can't run. Add "might not work" when functions are missing, and mark a game verified only
after it has been played.

**Decision needed (5): owned or demo.** Proposal: PortHub passes on what the player's own Steam account says, so an owner gets the full game and everyone
else the demo. Never a fixed "yes".

## What may come up later

| Risk | What to do about it |
|---|---|
| Games move to compiled GameMaker, DirectX or XNA in an update | Already checked at Set up. Offer the Linux version where it uses FNA, as Salt and Sanctuary's does. Terraria is worth a look |
| Another Steamworks version lacks calls again | Collect the calls of all known versions once, instead of game by game |
| Games with their own native libraries (FMOD, video, physics) | `dotnet_check.py` lists them before setup; keep a table of what exists for Android |
| Shaders that don't compile on other graphics chips (VA-11's CRT filter already fails) | Test both runners on the Mali phone (paired now, only Unity games tried so far) and on the Thor |
| Games that need a mouse or typing | Pointer mode per game. Typing a name works in Salt and Sanctuary, but its keyboard only opened at the first prompt |
| Saves in unexpected places | Check for every new game that saves land in `PortHub/<game>/Saves` and survive a restart |
| 64-bit-only phones | Both runners are 64-bit already; confirm on such a device |
| Changes in the projects our forks follow | Step 4's check before merging them |
| Two copies of each game take space (Salt and Sanctuary: 0.5 GB zip and 0.9 GB unpacked) | Let the launcher unpack once and drop the zip |
