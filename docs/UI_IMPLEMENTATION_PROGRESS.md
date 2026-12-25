# V4 UI: progress

Plan: "PortHub UI/UX Agent Design Specification v4". Branch `claude/ui-v4`, from 2f3fca9.

## Built

| Plan | What | Where |
|---|---|---|
| Colours, spacing, corners | One palette and one set of sizes for pages and panels | `ui/Theme.kt`, `ui/Panel.kt` |
| Game page | Art, name with its status, one main action, then the Overview / Installers / Storage tabs. The user's own pictures (2026-12-17) replace the plan's minimal page | `ui/GamePage.kt`, `ui/GameScreen.kt` |
| Installers tab | One card each: choose an installer, compatibility, permissions (blue, only while needed), setup steps, About this port (developer, version, licence, code, support), console version, community ports with OpenPortsGames' credit below them. Two columns sideways. Stores, systems and consoles show as logos. Long text opens on a press. From the user's pictures (2026-12-17); download sizes are left out because PortHub doesn't know them | `ui/InstallersTab.kt`, `ui/AboutPort.kt`, `ui/Logos.kt` |
| Manage game | From the top bar's menu | `ui/GamePage.kt` |
| Setup stages and checklist | From what the setup journal and jobs record, never guessed | `setup/SetupStages.kt`, `setup/SetupJournal.kt` |
| Activity | Active, needs attention, recent | `ui/ActivityScreen.kt` |
| Home, Library, Discover | Home / Library / Discover / Activity / Settings; favourites; filter chips; Discover opens on a front page with collections | `ui/HomeScreen.kt`, `ui/LibraryScreen.kt`, `ui/Explore.kt`, `store/Shelf.kt` |
| Game settings | Flat rows, underlined tabs | `ui/GameSettings.kt` |
| Save conflict | Two cards, then a separate confirm | `ui/CloudSaves.kt` |
| Settings | Personalisation / Game management / PortHub, each row with a page of its own | `ui/Explore.kt`, `ui/DeviceUi.kt` |
| Game pictures | From Steam for every store's games, matched by title. Where Steam has none: GOG then Epic for box art and headers, Epic then GOG for 16:9, by closest shape | `store/Artwork.kt` |
| Touch editor | Canvas with the selected control beside it (below it in portrait) | `ui/TouchUi.kt` |

## Greyed out until it exists

Each shows a short reason. To switch one on, remove its `later` text.

| Row | Waiting for | Where |
|---|---|---|
| Game page menu > Check for game updates | Update detection | `ManageGame` |
| Game settings > Graphics > Graphics driver, Unity games | Loading another driver in the Unity player | `laterDriver` |
| Game settings > Controls > Touch controls, ports without them | Touch controls in that port | `TouchUi.kt`, follows `recipe.touch` |
| Game settings > Saves, ports whose saves PortHub can't reach | A `saves` entry in the recipe | `SavesTab(can)` |
| Game settings > Saves > Upload to Steam Cloud | Upload tested with that game | `SavesTab(upload)`, follows `saves.upload` |
| Activity > a task's menu > Pause | Jobs that can pause | `ActiveCard` |
| Discover > Lightweight ports | Port sizes | `DiscoverFront` |
| Settings > Controller & touch | Default control profiles | `SettingsList` |
| Settings > Save management | One list of every game's saves | `SettingsList` |
| Settings > Support PortHub | A Ko-fi page to link to; built, off until then | `SettingsList` |
| Settings > Appearance > Theme | Other themes | `LibrarySettings` |
| Settings > Updates > Release channel | Preview releases | `SettingsScreen` |

## In the plan, not shown

PortHub doesn't record what these need, so the screens leave them out rather than make something up:

- Separate verify, runtime and shader stages
- Jobs that survive PortHub being closed
- One entry for a game owned in several stores
- "Recently updated" ports in Discover
- Download size before a setup starts

## Checks

- Unit tests pass, including `SetupStagesTest`.
- Screens with made-up data on an Android 16 emulator: 1920x1080 at 360 dpi, 1080x2340 at 420 dpi, and portrait at font size 1.5. Run one with
  `adb shell am instrument -w -e panel v4-play dev.porthub.test/dev.porthub.BridgeCheck`; the names are in `V4Shots.kt` and `PanelShots.kt`.

Not checked yet:

- Activity and Settings with real data on a handheld (Home, Library, Discover and game pages were opened on a Retroid Pocket 5)
- Pictures of Epic games
- D-pad order on every new page. Home, Discover, Settings and the game page's tabs were driven with controller keys on the emulator (`v4-app`), signed out
- A real setup, failed setup or permission wait on the new stage view
- Tablet width, 360 dp width, font size 1.3, offline, missing art
