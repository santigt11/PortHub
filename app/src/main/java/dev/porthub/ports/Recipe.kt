package dev.porthub.ports

import android.content.Context
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * How to turn an owned Steam game into a working Android port:
 * which depots to fetch, which APK to install, and where the port expects the data.
 */
@Serializable
data class Recipe(
    val id: String,
    val catalogId: String? = null,
    val name: String,
    /** The original game's title, used to match GOG/Epic copies (which have no Steam app id). */
    val game: String? = null,
    /** Other store titles for the same game (GOG/Epic names often add a subtitle or edition). */
    val aliases: List<String> = emptyList(),
    /** Cover art URL, for games without store art (console ports). */
    val cover: String? = null,
    val steamAppIds: List<Int> = emptyList(),
    val steam: SteamSpec = SteamSpec(),
    val apk: ApkSource,
    val data: DataSpec,
    val notes: String = "",
    /** The game's official Android version on Google Play, by package name. Its page links to it. */
    val androidApp: String? = null,
    /** Shop pages PortHub can't work out from [steamAppIds] and [androidApp], each opened and checked by hand (see StoreLinks). */
    val storeLinks: List<dev.porthub.store.StoreLink> = emptyList(),
    /**
     * What the player does inside the port to finish a semi-automatic setup, one short step each
     * ("Tap 'Select game files'.", "Pick Internal storage/PortHub/Celeste."). Shown on the game page.
     */
    val portSteps: List<String> = emptyList(),
    /**
     * Overrides where the game page lists this installer: true leads even if semi-automatic (a better
     * port overall), false goes under "Alternative installers" even if automatic. Null: [automatic] decides.
     */
    val primary: Boolean? = null,
    /** Set for ports that run from the user's own console backup instead of a store download. */
    val backup: BackupSpec? = null,
    /** Not yet confirmed to work with the Steam release; shown as a warning badge. */
    val experimental: Boolean = false,
    /**
     * The port's author hasn't published its code. The game page says so, and Set up asks before the first install.
     * PortHub never hosts such a port: its APK has to come from the author's own page.
     */
    val noSource: Boolean = false,
    /** The whole game is in the port's app, so installing it is all there is to do. */
    val gameIncluded: Boolean = false,
    /** The port imports files the player has to make on a computer first. */
    val needsComputer: Boolean = false,
    /**
     * Set up and played end to end on a device by PortHub's makers, or a port they made themselves. Everything
     * else (ports from the wider community, generic installers) shows an "Unverified" badge.
     */
    val verified: Boolean = false,
    /** The stores whose copy [verified] was earned with. A copy from another store can be a different build. */
    val verifiedStores: List<dev.porthub.store.Store> = listOf(dev.porthub.store.Store.STEAM),
    /**
     * Why PortHub can't set this port up (no installable APK, or it needs a different release of the game).
     * Shown instead of the setup steps; a hand-written entry also keeps the generic recipe from being offered.
     */
    val unavailable: String? = null,
    /** Where the port keeps the game's Steam Cloud saves. */
    val saves: SaveSpec? = null,
    /** How to start the port when it's a runner that needs the game's path; null: its launcher icon. */
    val launch: LaunchSpec? = null,
    /** How to start someone else's port at the right game, when it offers a way; null: its launcher icon. */
    val start: StartSpec? = null,
    /** Recipes whose app this port runs in (Counter-Strike's needs Xash3D's). Set up installs the missing ones. */
    val companions: List<String> = emptyList(),
    /** Set for games PortHub runs on Unity's own Android player: it builds the game's APK on the device. */
    val unity: UnitySpec? = null,
    /** Set for ports that import a game built into their own APK: PortHub adds the game to the port's APK on the device. */
    val embed: EmbedSpec? = null,
    /** Set for macOS games run by PortHub's macOS runner (tools/macos-runner): PortHub builds the game's app on the device. */
    val macos: MacosSpec? = null,
    /** Set for Keep Driving run by PortHub's Box64 + DXVK runner (tools/keepdriving-runner): PortHub builds the game's app on the device. */
    val keepDriving: KeepDrivingSpec? = null,
    /** Set for Into the Breach run by PortHub's Box64 + SDL2/gl4es/FMOD runner (tools/itb-runner): PortHub builds the app on the device. */
    val itb: ItbSpec? = null,

    /** Set for games run on Godot's own Android player (tools/godot-runner): PortHub builds the game's app on the device. */
    val godot: GodotSpec? = null,
    /** The port is a GameMaker runner: it plays bytecode, so a game compiled into its own program (YYC) is refused. */
    val gameMakerRunner: Boolean = false,
    /** The port runs the game's own .NET programs, so one made with a framework only Windows has (XNA, or MonoGame for DirectX) is refused. */
    val dotNetRunner: Boolean = false,
    /** What the game's Settings page can change about the port. */
    val settings: SettingsSpec? = null,
    /** Where the port's mod loader keeps its mods, for ports PortHub doesn't build itself. */
    val mods: ModsSpec? = null,
    /** Config files PortHub can't find by itself, and settings in them for the Settings page. */
    val config: ConfigSpec? = null,
    /** Android audio libraries for the optional Steam Hades runner. */
    val hadesAudio: LibsSpec? = null,
    /** Names the game across stores; null: its first Steam app id stands for it. Never proof of owning a store's copy. */
    val canonicalGameId: String? = null,
    /**
     * The game's code in the versions this setup was tested with: file -> its hashes ("sha1:…"). A copy with the same code works the same,
     * whichever store it's from; another version is still set up, but the player is told. Hashes come from files that were played, never
     * from guesses.
     */
    val tested: Map<String, List<String>> = emptyMap(),
    /**
     * The builds this recipe is known to work with; a download must be exactly one of them. Empty: any build that has what
     * the other fields ask for.
     */
    val builds: List<dev.porthub.builds.BuildVariant> = emptyList(),
) {
    val gameId: String get() = canonicalGameId ?: steamAppIds.firstOrNull()?.let { "steam:$it" } ?: id

    /** The system whose build this port needs, from any store. */
    val platform: dev.porthub.builds.Platform get() =
        dev.porthub.builds.Platform.of(steam.os) ?: dev.porthub.builds.Platform.WINDOWS

    /** What to ask [g]'s store for. GOG and Epic have no branches, depots or file lists to choose from. */
    fun buildRequest(g: dev.porthub.store.LibraryGame, branch: String) =
        if (g.store == dev.porthub.store.Store.STEAM) {
            dev.porthub.builds.BuildRequest(g.product, platform, steam.osArch, branch, steam.depots, steam.files)
        } else dev.porthub.builds.BuildRequest(g.product, platform)

    /** "none" recipes are launchers that fetch the game from Steam themselves. */
    val needsGameFiles: Boolean get() = data.mode != "none"

    /** PortHub builds the game's own app with one of its runners (Unity, macOS, Keep Driving or ITB). */
    val ownApp: Boolean get() = unity != null || macos != null || keepDriving != null || itb != null || godot != null

    /** The game's app, when PortHub builds it: those answer over the bridge ([PortBridge]). */
    val bridgePackage: String? get() = unity?.packageName ?: macos?.packageName ?: godot?.packageName
        ?: apk.packageName.takeIf { keepDriving != null || itb != null || hadesAudio != null }

    /** The game's number on Steam, when it only runs once Steam has confirmed that the player has it ([GodotSpec.needsSteam], [Il2cppSpec.needsSteam], [LaunchSpec.needsSteam]). */
    val steamCheck: Int? get() = steamAppIds.firstOrNull()?.takeIf { godot?.needsSteam == true || unity?.il2cpp?.needsSteam == true || launch?.needsSteam == true }

    /** PortHub can reach the port's saves. Hades hands them over itself (HadesSaves), so it has no [saves] folder. */
    val syncsSaves: Boolean get() = saves != null || hadesAudio != null
    /** The save folder also holds the game itself, such as "PortHub/Risk of Rain 2". */
    val savesAmongGame: Boolean get() = saves != null && saves.target.count { it == '/' } < 2
    fun canUploadSaves(store: dev.porthub.store.Store): Boolean =
        if (store == dev.porthub.store.Store.GOG) saves?.gogUpload == true else saves?.upload == true || hadesAudio != null

    /** The game can load a graphics driver other than Android's own: the macOS runner's games, Unity games with drivers, Keep Driving and Hades I. */
    val drivers: Boolean get() = macos != null || unity?.drivers == true || keepDriving != null || hadesAudio != null

    /**
     * PortHub's on-screen gamepad works in this game: every runner built by PortHub has a way to feed it to the game
     * (macOS, Keep Driving, ITB, Hades and Unity). Unity games that bring their own touch mod (Stacklands) keep it.
     */
    val touch: Boolean get() = macos != null || keepDriving != null || itb != null || hadesAudio != null ||
        (unity != null && !ownTouch)
    val ownTouch: Boolean get() = unity?.mods.orEmpty().any { "touch" in it }

    /** Whether the game's Settings page lists its mods: what the "Mod support" badge stands for. */
    val supportsMods: Boolean get() = mods != null || unity?.mods.orEmpty().isNotEmpty()

    /**
     * PortHub sets the game up all the way: the port finds the copied files by itself (PortHub's own
     * fork, or a port that searches a fixed folder), so nothing has to be picked inside the port.
     * A shared-folder port that still lists [portSteps] (a notice to accept, a tap to add the game) isn't.
     */
    val automatic: Boolean get() =
        (data.mode == "shared" || gameIncluded || ownApp || godot != null || embed != null) && unavailable == null && portSteps.isEmpty()

    /** The steps to finish inside the port: [portSteps], or generic ones for a staged or picked folder. */
    fun stepsInPort(): List<String> = portSteps.ifEmpty {
        when (data.mode) {
            "stage" -> listOf(
                "Open the port with Launch below.",
                "When it asks for your game files, pick Internal storage/${data.target}.",
            )
            "saf" -> listOf(
                "When PortHub opens the folder picker, choose the port's folder and tap 'Use this folder'.",
                "Then open the port with Launch below.",
            )
            else -> emptyList()
        }
    }
}

/**
 * Android's file picker lists internal storage under the device's name ("Retroid Pocket 5"), so the first of
 * [steps] that names a path there says so. [deviceName] is null or blank where the picker says "Internal storage".
 */
fun withStorageName(steps: List<String>, deviceName: String?): List<String> {
    val first = steps.indexOfFirst { "Internal storage/" in it }
    if (first < 0 || deviceName.isNullOrBlank()) return steps
    return steps.mapIndexed { i, step ->
        if (i == first) "$step (Android's file picker may list Internal storage as \"$deviceName\".)" else step
    }
}

/** The device's name as Android's file picker shows it. */
fun storageName(context: android.content.Context): String? =
    android.provider.Settings.Global.getString(context.contentResolver, "device_name")

/**
 * What a console port's README asks for (assets/console_inputs.json).
 * [pick]: "file", "folder", "either", "manual" (copy files where the port says), "pc" (prepared on a
 * computer first), "none" (needs no game files) or "gone" (the port's GitHub repo no longer exists).
 */
@Serializable
data class PortInput(
    val pick: String,
    val needs: String = "",
    /** The port wants an Xbox / Xbox 360 disc's files as a folder: PortHub can extract them from your ISO. */
    val iso: Boolean = false,
    /** Where the port reads the extracted disc from, relative to internal storage (else next to the ISO). */
    val extractTo: String? = null,
    /**
     * System files the port needs besides the game, dumped from the player's own console: codes of
     * [dev.porthub.backup.SystemFiles.Kind] ("switch-prod-keys", "gba-bios", …). PortHub checks the system files
     * folder for them; it never supplies them.
     */
    val requires: List<String> = emptyList(),
) {
    val picksFile get() = pick == "file" || pick == "either"
    val picksFolder get() = pick == "folder" || pick == "either"
    /** Nothing for PortHub to pick: setup only installs the port. */
    val noPick get() = !picksFile && !picksFolder
}

/** Which backups a console port accepts, and what it wants the file called. */
@Serializable
data class BackupSpec(
    /** "n64", "switch", … */
    val system: String,
    /** N64 header game ids (2 chars at 0x3C, e.g. "SM"); any region matches, the hash says if it's supported. */
    val n64Ids: List<String> = emptyList(),
    /** SHA-1 of dumps the port lists as supported (big-endian .z64 order for N64). */
    val sha1: List<String> = emptyList(),
    /** Switch program ids (16 hex digits). */
    val titleIds: List<String> = emptyList(),
    /** File name the port looks for, if it cares (e.g. "pd.ntsc-final.z64"). */
    val fileName: String? = null,
)

/**
 * Maps a game's Steam Cloud saves into the port: cloud files under [cloud] (e.g. "%GameInstall%Saves/") are copied,
 * keeping their sub-folders, to Internal storage/[target], the port's save folder. Files under any [exclude] prefix
 * (relative to [cloud]) are left out: some games sync more than saves, like NW.js's browser profile.
 */
@Serializable
data class SaveSpec(
    val cloud: String,
    val target: String,
    val exclude: List<String> = emptyList(),
    /**
     * Sync may also send the device's saves to Steam. Only for games whose port writes the PC version's own saves, and
     * doesn't sync with Steam by itself at the same time. Files the cloud doesn't have yet are only sent when [new] names them.
     */
    val upload: Boolean = false,
    /**
     * Leading folders of the cloud paths (relative to [cloud]) to leave out when placing them in [target], e.g. the
     * Steam account id folder some games put their saves under (Blasphemous: Savegames/<id>/savegame_0.save).
     */
    val stripFolders: Int = 0,
    /**
     * Some games keep each PC player's saves in a folder named after their Steam account id (Silksong:
     * `<SteamID>/user1.dat`), while the port runs without Steam and uses a fixed profile folder (`default/user1.dat`).
     * When set, the first folder of each cloud path under [cloud] is replaced by this name (and root files go inside it).
     */
    val cloudAccountFolder: String? = null,
    /**
     * The Steam account folder inside the game's cloud path, as Steam's UFS names it: `{64BitSteamID}`
     * (e.g. Blasphemous) or `{Steam3AccountID}` (e.g. Silksong). Used when uploading files the cloud doesn't have yet.
     */
    val cloudAccount: String? = null,
    /**
     * Other cloud roots for the same game (e.g. platform overrides in Steam UFS). [cloud] is preferred when the same
     * relative file is in several roots; aliases only add files missing from the primary root.
     */
    val cloudAliases: List<String> = emptyList(),
    /**
     * The game's own rule for which files Steam Cloud keeps ("savefiles" in Steam's data about the game), as paths in the save folder.
     * "*" stands for any part of a name. Such files are also sent when the cloud doesn't have them yet. GOG has rules of its own.
     */
    val new: List<String> = emptyList(),
    /** Like [cloud], for GOG's copy, where that can't be told from [cloud]. GOG's folders are written the way Steam writes them (GogCloudSaves). */
    val gog: String? = null,
    /** [upload], for GOG. */
    val gogUpload: Boolean = false,
) {
    private val newPaths by lazy { new.map { p -> pattern(p) } }

    /** `**` crosses folders; `*` stays inside one. Steam's UFS recursive patterns become `**` here. */
    private fun pattern(p: String): Regex {
        val out = StringBuilder()
        var i = 0
        while (i < p.length) {
            when {
                p.startsWith("**/", i) -> { out.append("(?:.*/)?"); i += 3 }
                p.startsWith("**", i) -> { out.append(".*"); i += 2 }
                p[i] == '*' -> { out.append("[^/]*"); i++ }
                else -> { out.append(Regex.escape(p[i].toString())); i++ }
            }
        }
        return Regex(out.toString(), RegexOption.IGNORE_CASE)
    }

    /** Whether [path], in the save folder, may be new in Steam Cloud. */
    fun mayBeNew(path: String) = newPaths.any { it.matches(path) }

    /** The same for the player's GOG copy. Null: PortHub doesn't know which of GOG's files belong here. */
    fun forGog(): SaveSpec? = (gog ?: cloud.takeIf { it.startsWith('%') })?.let { copy(cloud = it, upload = gogUpload) }
}

@Serializable
data class SteamSpec(
    val os: String = "windows",
    /** First branch that exists on the app is used; falls back to "public". */
    val branches: List<String> = listOf("public"),
    val osArch: String? = "64",
    /**
     * Exact depot ids to download, skipping DepotDownloader's os/arch/language filter (e.g. a
     * game's Linux depot). Empty: every depot that matches [os] and [osArch].
     */
    val depots: List<Int> = emptyList(),
    /**
     * Glob patterns, relative to the game folder, of the only files to download (e.g. a game's 720p assets
     * without its 1080p ones). Empty: every file of the depots.
     */
    val files: List<String> = emptyList(),
    /**
     * The versions of the game the port can run, for the player to choose from in the game's settings; the first is what
     * Set up uses until then. Only list a beta the port says it supports. Empty: no choice.
     */
    val versions: List<VersionSpec> = emptyList(),
)

/** A Steam [branch] (without a password) under the name the player sees. */
@Serializable
data class VersionSpec(val branch: String, val label: String)

const val DEFAULT_APK_PATTERN = """\.apk$"""

@Serializable
data class ApkSource(
    /** GitHub "owner/repo". */
    val repo: String? = null,
    /** "latest", or a tag such as "continuous". */
    val tag: String = "latest",
    val assetPattern: String = DEFAULT_APK_PATTERN,
    /** Used when the APK isn't on GitHub releases (e.g. a catalog download URL). */
    val directUrl: String? = null,
    val packageName: String? = null,
    /** Other release assets (regexes) the port needs next to the game files, e.g. a patch file. */
    val extraAssets: List<String> = emptyList(),
    /** A fix PortHub makes in the author's APK before installing it. */
    val patch: ApkPatch? = null,
)

/**
 * The DLC list a port reads: [lines], then the line from [packs] (Steam app id to line) for each pack Steam confirms
 * the account owns. Not written when there is none.
 */
@Serializable
data class OwnedDlcSpec(val file: String, val lines: List<String> = emptyList(), val packs: Map<Int, String>) {
    fun text(owned: Set<Int>): String? = packs.filterKeys { it in owned }.values.takeIf { it.isNotEmpty() }
        ?.let { (lines + it).joinToString("\n", postfix = "\n") }
}

/** [file] in [archive], one of the cabinets of Microsoft's June 2010 DirectX package. */
@Serializable
data class DirectXFile(val archive: String, val file: String)

@Serializable
data class DataSpec(
    /**
     * shared: copy into a fixed folder in shared storage the port reads directly.
     * stage:  copy into a shared folder, then the user picks it inside the port's importer.
     * saf:    the user picks a folder (often the port's own DocumentsProvider) and we copy into it, or into [target] below it.
     * private: the runner imports from a temporary read grant on the Steam download.
     * none:   nothing to copy; the port downloads or imports the game itself.
     */
    val mode: String,
    val target: String? = null,
    val include: List<String> = listOf("**"),
    /** Globs of files to leave out although [include] covers them. */
    val exclude: List<String> = emptyList(),
    /** A small file listing the DLC the player owns on Steam, for ports that ask for one. */
    val ownedDlc: OwnedDlcSpec? = null,
    /**
     * "shared" and "stage": Windows files the port reads next to the game that the game doesn't bring. PortHub gets them
     * from Microsoft's DirectX package, which Steam gives every account for its games to install.
     */
    val directX: List<DirectXFile> = emptyList(),
    /**
     * Globs of files to delete from [target] when [include] doesn't cover them: left there by a PortHub that copied
     * more than the port can handle.
     */
    val remove: List<String> = emptyList(),
    val requiredFiles: List<String> = emptyList(),
    val safHint: String? = null,
    /**
     * A file or folder name that marks the game's root inside the download (e.g. "GEODATA"). The
     * shallowest folder holding it becomes the root that [include] and [target] are relative to, so
     * a store build with an extra wrapper folder still lands where the port looks.
     */
    val rootMarker: String? = null,
    /** Pack the matched files into one ZIP of this name in [target] (for ports that import a ZIP). */
    val zipAs: String? = null,
    /** A LÖVE game shipped inside a Windows .exe: write it out as a .love in [target] instead of copying files. */
    val love: LoveSpec? = null,
    /**
     * Move the files out of the download instead of copying them (big games: no second copy while setting up).
     * The download is left without them, so setting up again downloads them again.
     */
    val move: Boolean = false,
    /** Put [target] on the SD card when the download is there, for ports that can read the card. */
    val besideDownload: Boolean = false,
    /** Thousands of tiny files, which Android makes very slowly on an SD card: the download goes to internal storage when there's room. */
    val manyFiles: Boolean = false,
    /**
     * "shared" and "stage": text files to add to [target] after the copy, path to lines, such as settings the port
     * reads. One that's already there is left alone, so the player's own settings stay.
     */
    val defaults: Map<String, List<String>> = emptyMap(),
    /** "shared" and "stage": files the port wants under another name, path in the download to path in [target]. */
    val rename: Map<String, String> = emptyMap(),
    /** "shared" and "stage": folders of the download to put in [target] as one uncompressed ZIP each, folder to ZIP name. */
    val pack: Map<String, String> = emptyMap(),
    /** "shared" and "stage": changes to small text files as they're copied, path in the download to [from, to] pairs. */
    val edits: Map<String, List<List<String>>> = emptyMap(),
)

/**
 * [exe]: the fused LÖVE executable, relative to the download. [out]: the .love written to the target folder.
 * [patches]: file inside the game -> [from, to] text replacements (e.g. turning off a Steam-only layer).
 * [drop]: path prefixes inside the game to leave out (Windows-only libraries).
 * [glslEs]: path prefixes of shader files to make OpenGL ES compatible ([GlslEs]): LÖVE on Android uses GLES.
 */
@Serializable
data class LoveSpec(
    val exe: String,
    val out: String = "game.love",
    val patches: Map<String, List<List<String>>> = emptyMap(),
    val drop: List<String> = emptyList(),
    val glslEs: List<String> = emptyList(),
)

/**
 * A port that imports a game built into its own APK (CelesteAndroid's "personal APK"): PortHub adds the player's
 * game files to the port's release APK under assets/[assetsDir] and signs it on the device ([EmbedBuilder]).
 */
@Serializable
data class EmbedSpec(
    /** Folder under the APK's assets/ that the port imports from on first start (CelesteAndroid: "game"). */
    val assetsDir: String,
    /** Globs (relative to the game folder) left out of the APK, such as installers the port never reads. */
    val exclude: List<String> = emptyList(),
)

/**
 * Starts a port PortHub didn't make at [activity], with the [extras] that activity documents or reads in its source.
 * Unlike [LaunchSpec] it passes nothing of PortHub's own and gets no home-screen app.
 */
@Serializable
data class StartSpec(
    val activity: String,
    val extras: Map<String, String> = emptyMap(),
    /**
     * [activity] skips the port's own request for file access, so until the player has allowed it the port is
     * started from its launcher icon instead.
     */
    val needsFileAccess: Boolean = false,
)

/**
 * Starts the port at [activity] (in its package) with the absolute path of Internal storage/[gamePath] as the
 * "porthub_game_path" extra, for runners that open a game PortHub prepared (PortHub's LÖVE build).
 */
@Serializable
data class LaunchSpec(
    val activity: String,
    val gamePath: String,
    /**
     * On-screen controls for phones, passed as the "porthub_touch" extra: `dpad=arrows;A=Z:Jump;B=X:Attack;...`
     * (Android key names without KEYCODE_, then the button's label). They hide while a controller is used.
     */
    val touch: String? = null,
    /** Name the runner shows for the game ("porthub_title"; PortHub's Butterscotch build). */
    val title: String? = null,
    /** The controller drives the mouse ("porthub_pad_mouse"), for games played with the mouse. */
    val padMouse: Boolean = false,
    /**
     * The controller as keyboard and mouse ("porthub_pad_keys"), for GameMaker games that don't read one: `move` lists the key codes for
     * up, left, down and right on the left stick and d-pad, `buttons` gives a key code (or -1, -2, -3 for the mouse buttons) by button
     * number, and the right stick points the mouse (PadKeys in PortHub's Butterscotch build).
     */
    val padKeys: kotlinx.serialization.json.JsonObject? = null,
    /** The mod loader to play with ("porthub_mod_loader"; "tmodloader" in PortHub's Rotating Art Launcher build, which downloads it). */
    val modLoader: String? = null,
    /** What runs the game asks whether the player owns it on Steam: as [GodotSpec.needsSteam], with the answer sent along with the start. */
    val needsSteam: Boolean = false,
    /** The game is told the device's real screen size ("porthub_display"), for ones that fit their window to it. Others see their own window's. */
    val display: Boolean = false,
    /**
     * On-screen controls for PortHub's Butterscotch build ("porthub_layout"): a list of Butterscotch layout
     * elements (Key, AnalogJoystick, Joystick, Menu, FastForward, MouseButton). id, opacity, label and trigger may
     * be left out. Without it the game gets Butterscotch's default arrows + Z/X/C layout.
     */
    val layout: kotlinx.serialization.json.JsonArray? = null,
) {
    /** Whether the game itself is in the shared storage at [root]: one runner's app is there for all of its games. */
    fun placed(root: java.io.File, required: List<String>): Boolean {
        val game = java.io.File(root, gamePath)
        return game.isFile || game.isDirectory && required.all { java.io.File(game, it).exists() }
    }
}

/**
 * A Unity game run on Unity's Android player ([dev.porthub.ports.UnityBuilder]): Linux or Windows builds of Unity
 * 2017.4, 2019.4, 2021 and 2022 ([classLibs], [gles3], [gles3Bundles]) and Mono64 games ([mono64]) such as
 * Blasphemous (Unity 2017.4) and Silksong (Unity 6000). PortHub downloads Unity's Android player from Unity's
 * server ([player]), patches or converts the game with the bundled unity-runner tools and builds and signs an APK
 * for it on the device. Nothing of Unity's or the game's ships with PortHub.
 */
@Serializable
data class UnitySpec(
    val player: UnityPlayerSpec,
    /** The game's data folder inside the download, e.g. "EtG_Data". */
    val dataDir: String,
    /** Package of the game's APK; one per game. */
    val packageName: String,
    /** Desktop-only native libraries whose calls become stubs (patcher argument). */
    val stubLibs: List<String> = emptyList(),
    /** Route Wwise calls to PortHub's own sound player. */
    val akplayer: Boolean = false,
    /** Settings edits ("field=value", "AudioManager.field=value", "BuildSettings.field=value"). */
    val settings: List<String> = emptyList(),
    /** Files from the download copied next to the bundles: download path -> path under StreamingAssets. */
    val streamingExtras: Map<String, String> = emptyMap(),
    /** Folders under StreamingAssets left out of the copy, e.g. "Audio" while the game's sound isn't supported. */
    val streamingSkip: List<String> = emptyList(),
    /** Windows builds of Unity 2018+: the Linux Mono class libraries, from Unity's Linux Editor. */
    val classLibs: UnityClassLibsSpec? = null,
    /** Serialized files (under the data folder) whose Direct3D 11-only shaders get OpenGL ES 3 programs; "*" matches within a name ("level*"). */
    val gles3: List<String> = emptyList(),
    /**
     * The asset bundles in StreamingAssets get the same treatment once copied to shared storage (GLES3 programs,
     * instancing off, Android build target): for games whose shaders live in bundles (Bomb Rush Cyberfunk).
     */
    val gles3Bundles: Boolean = false,
    /** boot.config keys removed from the game's boot.config, e.g. "gfx-enable-gfx-jobs". */
    val bootConfigRemove: List<String> = emptyList(),
    /** Unity command-line options for the player, e.g. "-force-gles30". */
    val unityArgs: String = "",
    /** APIs written to BuildSettings.m_GraphicsAPIs (21 Vulkan, 11 GLES3, 17 GLCore). Empty: pmu's default (GLES3). */
    val graphicsApis: List<Int> = emptyList(),
    /**
     * APIs the game can run on, when narrower than the default: every entry of [graphicsApis] must be one of these,
     * and empty means no extra limit. Blasphemous: [11] (GLES3 only; Vulkan breaks its VideoPlayer/splash).
     * It is a recipe guard: a later UI that lets the player choose APIs must limit choices to this list too.
     */
    val allowedGraphicsApis: List<Int> = emptyList(),
    /**
     * Loads PortHub's libvulkan.so proxy with AdrenoTools and offers the driver picker in PortHub. Needs Vulkan (21)
     * in [graphicsApis], shaders with Vulkan programs and the [mono64] path.
     */
    val drivers: Boolean = false,
    /** Gamepads for desktop builds of the Input System package (PortHub.AndroidInput, tools/unity-runner/androidinput). */
    val androidInput: Boolean = false,
    /** PortHub's own assemblies (app assets unity/<name>) that replace the game's of the same name (patcher PATCH_REPLACE). */
    val replace: List<String> = emptyList(),
    /**
     * Unity 5 games too big for an APK (over 4 GB): the data goes to uncompressed zips in Internal
     * storage/PortHub/<game>/Data, which the player mounts (porthub.properties "data="), instead of into the APK.
     */
    val dataZips: Boolean = false,
    /**
     * Unity 2018+ games too big for an APK: the streamed data (.resS and .resource files: textures, meshes, sounds,
     * videos) goes to Internal storage/PortHub/<game>/Data, and the game's data names it there by its full path. The
     * rest stays in the APK. Darkwood streams 4.1 GB.
     */
    val streamsInShared: Boolean = false,
    /** Frame rate target, set where the game sets its vsync option. Android players run at 30 fps without one. */
    val frameRate: Int? = null,
    /** Options the game reads from its own command line (Environment.GetCommandLineArgs), e.g. "-forceTexUnload". */
    val gameArgs: String = "",
    /**
     * Copy the game's StreamingAssets to shared storage. Off for games whose StreamingAssets the player can't use.
     * Mono64 games use [Mono64Spec.convertStreaming] instead.
     */
    val streaming: Boolean = true,
    /**
     * Application.dataPath (and the working folder in Mono builds) becomes Internal storage/PortHub/<folder>, for games
     * that write there (Risk of Rain 2 keeps its user profiles, mods list and config in it; SIGNALIS writes
     * <dataPath>/save).
     */
    val dataPathInShared: Boolean = false,
    /**
     * Drop the keys Android adds for gamepad buttons an app doesn't take (Start and A become Enter, Select becomes
     * Menu). The game still sees the buttons themselves. For games where Enter does something unwanted: Risk of Rain
     * 2 opens its chat box, and with it the on-screen keyboard.
     */
    val noPadFallbackKeys: Boolean = false,
    /**
     * The same for the keys Unity's own player makes from gamepad buttons (Start as Return, the shoulders as Shift):
     * the game's code reads no keyboard keys while a gamepad button is down. For games that switch between gamepad and
     * keyboard prompts by what was used last: Darkwood left gamepad mode on every press of Start.
     */
    val noPadKeyboardKeys: Boolean = false,
    /**
     * Unity PlayerPrefs integers set the first time the game starts (keys the game hasn't saved yet), for settings
     * that suit the device better than the game's own defaults. TUNIC: SSAO and depth of field off, which keeps
     * 1080p at 60 fps on the Retroid. Players can still change them in the game's options.
     */
    val playerPrefs: Map<String, Int> = emptyMap(),
    /**
     * Environment variables set before Unity's player starts, as "NAME=value". Risk of Rain 2 sets
     * GC_FREE_SPACE_DIVISOR=1: Mono's collector (incremental mode crashes it) then pauses the game a third as often.
     */
    val env: List<String> = emptyList(),
    /**
     * Mono64 with the incremental collector ([env] UA_MONO64_GC_SLICE): the game's own GCManager forces blocking full
     * collections (ForceCollect/Collect) at zone loads and similar moments; let Mono's incremental collector handle
     * them instead (patcher PATCH_GC_SKIP). Silksong: pauses drop from ~64 ms to 1-18 ms.
     */
    val skipBlockingGc: Boolean = false,
    /**
     * Game mods PortHub ships for the game's own mod loader: folders under assets/unity/mods, copied to the saves
     * folder's Mods/ (e.g. "porthub_touch", tools/unity-runner/mods/stacklands-touch).
     */
    val mods: List<String> = emptyList(),
    /**
     * Windows IL2CPP builds: the game's code (GameAssembly.dll) runs translated on Unity's arm64 IL2CPP player through
     * PortHub's IL2CPP loader (tools/unity-runner/il2cpp) instead of being patched for Mono.
     */
    val il2cpp: Il2cppSpec? = null,
    /**
     * Fixed resolution heights for the patched video options (PATCH_RESOLUTIONS), e.g. 480,720,900,1080. Empty: the
     * patcher's default (the native size, 720p and 900p).
     */
    val resolutions: List<Int> = emptyList(),
    /**
     * Unity Mono games run on the arm64 IL2CPP player through PortHub's Mono64 bridge, with the game's data converted
     * on the device by pmu: Unity 2017.4 (Blasphemous) or Unity 6000 (Silksong). Null: the regular Unity runner.
     */
    val mono64: Mono64Spec? = null,
    /** Other players the game can run on, such as a 64-bit one ([dev.porthub.device.RuntimeResolver]). The best comes first. */
    val others: List<UnityRuntime> = emptyList(),
    /** Which of [others] this is set up with. Not for recipes.json: PortHub fills it in. */
    val runtime: String? = null,
) {
    /** Fails early if the recipe asks for a combination the builder can't fulfil. */
    fun validate() {
        val knownApis = setOf(11, 17, 21)
        require(graphicsApis.all { it in knownApis }) {
            "graphicsApis: only 11 (GLES3), 17 (GLCore) and 21 (Vulkan) are supported"
        }
        require(graphicsApis.size == graphicsApis.distinct().size) { "graphicsApis has repeated values" }
        require(allowedGraphicsApis.all { it in knownApis }) {
            "allowedGraphicsApis: only 11 (GLES3), 17 (GLCore) and 21 (Vulkan) are supported"
        }
        require(allowedGraphicsApis.size == allowedGraphicsApis.distinct().size) { "allowedGraphicsApis has repeated values" }
        require(allowedGraphicsApis.isEmpty() || graphicsApis.all { it in allowedGraphicsApis }) {
            "graphicsApis has APIs the game doesn't support (allowed: ${allowedGraphicsApis.joinToString()})"
        }
        require(!drivers || 21 in graphicsApis) { "drivers=true needs Vulkan (21) in graphicsApis" }
        require(!drivers || mono64 != null) { "drivers=true is only integrated in mono64 recipes" }
        require(mono64?.managedPatcher?.matches(Regex("[a-z0-9_]+")) != false) {
            "managedPatcher: use lowercase letters, digits or _"
        }
    }
}

/**
 * A Mono64 game's conversion settings, under assets/unity/[assets]: the pmu convert config, optional Mono class
 * libraries and etc/mono config, a video-shader replacement, and which optional build stages apply.
 */
@Serializable
data class Mono64Spec(
    /** Folder under assets/unity holding [config], the optional class libraries, etc/mono and unity_builtin_extra. */
    val assets: String,
    /** pmu convert config, relative to [assets]. */
    val config: String = "convert.json",
    /**
     * PortHub managed patcher to run after PortHub's shims: the native library `libporthub_<name>.so` in PortHub's
     * jniLibs (Blasphemous: "blasphemous"). Null: no second patcher.
     */
    val managedPatcher: String? = null,
    /** Convert the game's FMOD banks and package PortHub's FMOD player (Blasphemous). */
    val fmod: Boolean = false,
    /**
     * Include StreamingAssets in pmu's convert/android-data run and copy the converted assets (Addressables bundles,
     * target Android, ASTC textures) from the Android output to shared storage instead of copying the original ones
     * (Silksong). Off: StreamingAssets is copied unchanged from the download.
     */
    val convertStreaming: Boolean = false,
    /** Pass --no-inline-textures to pmu android-data, keeping .resS files separate (Unity 6000 Addressables builds). */
    val noInlineTextures: Boolean = false,
    /** Pass --no-verify to pmu android-data for huge builds whose converted bundles are too slow to re-verify. */
    val noVerify: Boolean = false,
)

/** Another Unity player for the same game and saves. Its app replaces the one built with the recipe's own player. */
@Serializable
data class UnityRuntime(
    val id: String,
    /** "Unity 2021.3, 64-bit" */
    val name: String,
    /** Still being tried: only used when the player picks it. */
    val experimental: Boolean = true,
    val player: UnityPlayerSpec,
    /** Null: the recipe's own. */
    val classLibs: UnityClassLibsSpec? = null,
    /** Set up and played on a device by us, as [Recipe.verified]. */
    val verified: Boolean = false,
)

/**
 * How PortHub's IL2CPP loader runs the game. The game's code and il2cpp_data go to Internal storage/PortHub/<game>/Game,
 * its data to uncompressed zips in Data, FMOD banks (StreamingAssets) to StreamingAssets, saves to Saves.
 */
@Serializable
data class Il2cppSpec(
    /** Gamepad face buttons: "gamepad" (A is buttonSouth) or "incontrol" (rotated for games that read InControl's actions). */
    val pad: String = "gamepad",
    /** The Retroid's D-pad reports a hat axis: also send it as D-pad keys (GameActivity hatDpad=on). */
    val hatDpad: Boolean = true,
    /** FMOD's arm64 libraries, for games that use FMOD (fetched on the device, pinned). */
    val fmod: LibsSpec? = null,
    /**
     * Give the Steam stand-in the signed-in account's SteamID64 (loader steamid=), for games that name their save folder
     * after it, so Steam Cloud downloads land where the game looks.
     */
    val steamId: Boolean = false,
    /** The game closes unless Steam is running: as [GodotSpec.needsSteam]. A copy from another store is told that Steam isn't there. */
    val needsSteam: Boolean = false,
    /** Loader computeBuffers=: "cpu" keeps ComputeBuffers in memory and draws indirect instancing from a texture (GLES 3.0). */
    val computeBuffers: String? = null,
    /** Loader patch=: byte patches to GameAssembly.dll ("rva:old hex:new hex;..."), applied only where the old bytes match. */
    val patch: String? = null,
    /**
     * Move the data into zips in Internal storage/PortHub/<game>/Data that the loader mounts (needed past the APK's 4 GB).
     * Off: the data stays in the APK. The loader finds the mount function in Unity 2020's engine only.
     */
    val dataZips: Boolean = true,
)

/** Android libraries inside a public zip ([url]): entry -> SHA-256. Read by HTTP range requests, not downloaded whole ([RemoteLibs]). */
@Serializable
data class LibsSpec(val url: String, val files: Map<String, String>)

/** Unity's Android Support package for one Unity version (the macOS .pkg: xar + gzip cpio). */
@Serializable
data class UnityPlayerSpec(
    val version: String,
    val url: String,
    val sha256: String,
    val size: Long,
    /** The engine's native libraries, as paths in the package; they go to the APK's lib/armeabi-v7a. */
    val libs: List<String> = listOf(
        "Variations/mono/Release/Libs/armeabi-v7a/libmain.so",
        "Variations/mono/Release/MonoLibs/armeabi-v7a/libmono.so",
        "Variations/mono/Release/Libs/armeabi-v7a/libunity.so",
    ),
    /** Apply the unity-runner's libunity.so patches (Unity 2017.4.27f1 players, and 2017.4.40f1 arm64's one job worker). */
    val patchLibunity: Boolean = true,
    /** The player's Java classes in the package (the IL2CPP player's are under Variations/il2cpp). */
    val classes: String = "Variations/mono/Release/Classes/classes.jar",
    /** The APK folder the engine libraries go to: armeabi-v7a (Mono players) or arm64-v8a (IL2CPP). */
    val abi: String = "armeabi-v7a",
    /** Unity's 64-bit player on PortHub's own Mono (tools/unity-runner/mono64): it runs the same C# files as the 32-bit one. */
    val mono64: Boolean = false,
    /** Files another player of the same game uses from this package, kept so that switching doesn't download it again. */
    val alsoKeep: List<String> = emptyList(),
)

/**
 * Where Unity keeps the Linux Mono class libraries for one Unity version: [folder] inside the Linux Editor's tar.xz
 * ([url]). [digest] is [dev.porthub.ports.UnityClassLibs.digest] of the folder; [download] is about how much of the
 * archive is read before the folder is complete (for progress).
 */
@Serializable
data class UnityClassLibsSpec(
    val version: String,
    val url: String,
    val folder: String,
    val digest: String,
    val download: Long,
)

@Serializable
private data class RecipeFile(val version: Int, val recipes: List<Recipe>)

val PortJson = Json { ignoreUnknownKeys = true; isLenient = true; coerceInputValues = true }

class RecipeRepository(val all: List<Recipe>) {
    constructor(context: Context) : this(buildList {
        addAll(context.assets.open("recipes.json").use { parse(it.readBytes().decodeToString()) })
        if (context.assets.list("hades")?.contains("runner.apk") == true) {
            val recipe = context.assets.open("hades/recipe.json").use { parse(it.readBytes().decodeToString()).single() }
            add(recipe.copy(unavailable = recipe.unavailable ?: HadesSetup.incompatibility(context)))
        }
    })

    companion object {
        /** Reads a recipes.json file. */
        fun parse(text: String): List<Recipe> = PortJson.decodeFromString(RecipeFile.serializer(), text).recipes
    }

    /** Catalog ports with a recipe of our own. */
    val covered: Set<String> by lazy { all.mapNotNullTo(HashSet()) { it.catalogId } }

    /** Each recipe's titles, ready to compare. */
    private val titles: Map<String, List<String>> by lazy { all.groupBy({ it.id }) { r -> (listOfNotNull(r.game) + r.aliases).map(Catalog::normalize) }.mapValues { it.value.flatten() } }

    /** Why this device can't run a recipe ([dev.porthub.device.DeviceProfiles.blocked]); null: it can, or that isn't certain. */
    var blocked: (Recipe) -> String? = { null }

    /** Whether this copy of the game was found to have the same code as a version the recipe was tested with ([Recipe.tested]). */
    var testedCode: (dev.porthub.store.LibraryGame, Recipe) -> Boolean = { _, _ -> false }

    /** The recipe with what this device runs it on ([dev.porthub.device.RuntimeResolver]). */
    var runtime: (Recipe) -> Recipe = { it }

    fun forApp(appId: Int): List<Recipe> = all.filter { appId in it.steamAppIds }

    /** Steam games match by app id; GOG/Epic games by title against [Recipe.game]. */
    fun forGame(g: dev.porthub.store.LibraryGame): List<Recipe> = matching(g).map(runtime).map { r ->
        if (r.verified && g.store != dev.porthub.store.Store.BACKUP && g.store !in r.verifiedStores && !testedCode(g, r)) r.copy(verified = false) else r
    }.map { r ->
        val systems = g.store.platforms
        // Said before gigabytes of the wrong files are downloaded.
        if (systems != null && r.needsGameFiles && r.platform !in systems && r.unavailable == null) r.copy(
            unavailable = "Needs the game's ${r.platform.label} build. From ${g.store.label}, PortHub can only download " +
                "${systems.joinToString(" and ") { it.label }} builds, so this works with the Steam copy only.",
        ) else if (r.unavailable == null) blocked(r)?.let { r.copy(unavailable = it) } ?: r else r
    }

    private fun matching(g: dev.porthub.store.LibraryGame): List<Recipe> = all.filter { r ->
        val appId = g.steamAppId
        if (r.hadesAudio != null) g.store == dev.porthub.store.Store.STEAM && appId == 1145360
        else if (g.store == dev.porthub.store.Store.BACKUP) {
            // The scanner already matched the dump by hash / header id / title id.
            r.id in g.meta["recipes"].orEmpty().split(',')
        } else if (r.backup != null) false
        else if (appId != null) appId in r.steamAppIds
        // Launcher-only recipes with Steam app ids fetch the game from Steam themselves, so they only fit Steam
        // copies; one without (a launcher that signs in to GOG, say) matches GOG/Epic copies by title.
        else (r.needsGameFiles || r.steamAppIds.isEmpty()) && titles.getValue(r.id).any { Catalog.sameKey(Catalog.normalize(g.name), it) }
    }

    /**
     * The first of the recipe's branches the game has. When the game's branches aren't known (Steam named it only
     * through its owned-games list), the recipe's preferred branch is tried as is. [wanted], the player's choice of
     * [SteamSpec.versions], comes first while the game still has it: betas come and go.
     */
    fun chooseBranch(recipe: Recipe, available: List<String>, wanted: String? = null): String =
        if (wanted != null && recipe.steam.versions.any { it.branch == wanted } && (available.isEmpty() || wanted in available)) wanted
        else if (available.isEmpty()) recipe.steam.branches.firstOrNull() ?: "public"
        else recipe.steam.branches.firstOrNull { it in available } ?: "public"
}

/**
 * A macOS (arm64) build run by PortHub's macOS runner, libporthub_macos.so: the game's own executable and dylibs,
 * loaded on Android stand-ins for macOS's libraries (tools/macos-runner). The game files go to [DataSpec.target] (the
 * root folder) and the app's package is [ApkSource.packageName]; PortHub builds a small app for the game on the device
 * (MacBuilder) that runs them from there.
 */
@Serializable
data class MacosSpec(
    /** Package of the game's app; one per game. */
    val packageName: String,
    /** The folder holding the game's .app, relative to shared storage, e.g. "PortHub/Hades II/Game". */
    val root: String,
    /** The executable, relative to [root], e.g. "Hades II.app/Contents/MacOS/Hades II". */
    val exe: String,
    /** The game's home folder (its saves and settings), relative to shared storage. */
    val home: String,
)

/**
 * Keep Driving run by PortHub's Box64 + DXVK runner (tools/keepdriving-runner): the Windows GameMaker YYC build is
 * executed inside the app by Box64 and DXVK on Vulkan, with a user-selectable graphics driver over the bridge.
 * The game files go to [DataSpec.target] and the saves to [SaveSpec.target], both in shared storage; the app's package
 * is [ApkSource.packageName]. PortHub builds a small app for the game on the device (KeepDrivingBuilder) that runs the
 * files from there. This marker tells PortHub to build that app.
 */
@Serializable
class KeepDrivingSpec

/**
 * Into the Breach run by PortHub's Box64 + SDL2/gl4es/FMOD runner (tools/itb-runner): the Linux x64 build runs with
 * Box64, our SDL2 stand-in, gl4es on GLES 2 and FMOD's arm64 Android libraries. The game files go to
 * [DataSpec.target], the saves (XDG_DATA_HOME/IntoTheBreach) to [SaveSpec.target], both shared; PortHub builds a small
 * app for the game on the device (ItbBuilder). [fmod] pins the two Android FMOD libraries, downloaded on the device.
 */
@Serializable
data class ItbSpec(val fmod: LibsSpec)

/**
 * A desktop build of a Godot game, run by Godot's own Android player. The game file goes to [DataSpec.target] as it is; PortHub builds a
 * small app for the game on the device (GodotBuilder) that runs it from there.
 */
@Serializable
data class GodotSpec(
    /** Package of the game's app; one per game. */
    val packageName: String,
    /** The version of Godot's player that runs the game: the one it was made with, or another patch release of it (4.4.x). PortHub needs a template for it (tools/godot-runner/template). */
    val version: String,
    /** Godot's engine for Android, of the same version. */
    val engine: LibsSpec,
    /** The .pck, or the .exe with the pack inside, relative to [DataSpec.target]. */
    val pack: String,
    /** The game's user:// folder (its saves and settings), relative to shared storage. */
    val saves: String,
    /** The game closes unless Steam is running. PortHub asks Steam whether the player has it before each start ([PortBridge.steam]). */
    val needsSteam: Boolean = false,
    /**
     * What to load one by one before the game's first scene is ready, as "autoload/property/field": the autoload's list or dictionary of
     * things, and which field of each names a scene. For games that ask for many at once and hang: Godot's loading threads can wait for each
     * other's script and shader locks for good. What's loaded already is handed to the game without a thread.
     */
    val loadFirst: String = "",
    /** Run with Godot's OpenGL renderer: for games that crash a graphics chip's Vulkan driver. Looks plainer, so only where it's needed. */
    val opengl: Boolean = false,
    /** For games written in C#. [engine] is then Godot's build with C# support, from its GitHub release. */
    val dotnet: DotnetSpec? = null,
    /**
     * Android libraries of add-ons the game is made with, from their makers' own releases. The game's pack says how to start them; its PC
     * copy just doesn't bring them.
     */
    val addons: List<LibsSpec> = emptyList(),
)

/** The code of a Godot game written in C#, and the .NET that runs it ([GodotDotnet]). */
@Serializable
data class DotnetSpec(
    /** The game's assembly, without .dll. */
    val name: String,
    /** The folder with it, next to the game's .exe, relative to [DataSpec.target]. */
    val folder: String,
    /** Microsoft's .NET for Android (Microsoft.NETCore.App.Runtime.linux-bionic-arm64), of the same main version as the game's. */
    val version: String,
    val url: String,
    val sha256: String,
)
