package dev.porthub.vault

import dev.porthub.builds.BuildCheck
import dev.porthub.builds.BuildInspection
import dev.porthub.builds.BuildInspector
import dev.porthub.builds.BuildPaths
import dev.porthub.builds.BuildRequest
import dev.porthub.builds.DotNetFile
import dev.porthub.builds.GameMakerFile
import dev.porthub.builds.OtherGameException
import dev.porthub.builds.WrongBuildException
import dev.porthub.ports.Catalog
import dev.porthub.ports.DataPlacer
import dev.porthub.ports.Recipe
import java.io.IOException

/** A file in a folder the player picked. [path] is relative to that folder. [size] is -1 when Android doesn't know it. */
data class SourceFile(val path: String, val size: Long, val modified: Long)

/**
 * A game found in a picked folder. [root] is the game's own folder in it ("" for the folder itself), and the paths of [files],
 * the ones a setup needs, are relative to that. [missing] are files the port asks for that aren't there.
 */
class LocalBuild(val root: String, val files: List<SourceFile>, val missing: List<String>, val found: BuildInspection) {
    val bytes: Long get() = files.sumOf { it.size }

    /** Where [file] is in the picked folder. */
    fun source(file: SourceFile) = if (root.isEmpty()) file.path else "$root/${file.path}"
}

/** Tells whether a folder of the player's own holds the game a recipe needs, before anything is copied from it. */
object LocalCheck {
    /** More than any game here has: the player picked something much bigger than a game. */
    const val MAX_FILES = 100_000
    const val MAX_DEPTH = 32

    /** How far below the picked folder the game's own folder is looked for. */
    private const val ROOT_DEPTH = 3
    private const val PROGRAM_DEPTH = 4
    private const val MAX_PROGRAMS = 60

    /** The files that show it's the right game. A recipe without any can't tell a wrong folder, so it doesn't take one. */
    private fun required(recipe: Recipe): List<String> = recipe.data.requiredFiles + listOfNotNull(recipe.unity?.dataDir)

    /** Whether [recipe] can be set up from a folder. Hades checks its files by its own signed list, console games by theirs. */
    fun supports(recipe: Recipe): Boolean = recipe.unavailable == null && recipe.needsGameFiles && recipe.data.mode != "source" &&
        recipe.hadesAudio == null && recipe.backup == null && required(recipe).isNotEmpty()

    /** Which copy of the game [recipe] takes, for somebody who has to find theirs. Null when it takes none. */
    fun needs(recipe: Recipe): String? = names(recipe)?.let { "You need the game's ${recipe.platform.label} version. PortHub looks for $it in it." }

    /** The files that show it's the right game, by name alone. Empty when [recipe] takes none. */
    fun files(recipe: Recipe): List<String> = if (!supports(recipe)) emptyList() else required(recipe).map { it.substringAfterLast('/') }.distinct()

    private fun names(recipe: Recipe) = files(recipe).take(2).joinToString(" and ").ifEmpty { null }

    /**
     * The [recipes] whose game may be among [paths], by file names alone: a quick look before [find], which reads the files.
     * Files such as data.win are in many games, so this can name too many, never too few.
     */
    fun candidates(paths: List<String>, recipes: List<Recipe>): List<Recipe> {
        val names = HashSet<String>()
        for (path in paths) path.split('/').mapTo(names) { it.lowercase() }
        return recipes.filter { r -> files(r).let { all -> all.isNotEmpty() && all.count { it.lowercase() in names } * 2 > all.size } }
    }

    /** Globs of the files [recipe]'s setup reads. The .cab files are Microsoft's, some of which a game brings along. */
    fun wanted(recipe: Recipe): List<String> = recipe.steam.files.ifEmpty {
        recipe.data.include + if (recipe.data.directX.isEmpty()) emptyList() else listOf("**/*.cab")
    }

    /**
     * Finds [recipe]'s game among [all] files of a picked folder. [read] gets bytes of one: from where, and how many. Throws [WrongBuildException]
     * when it's another game, or a build this recipe can't use. With [anyway] it takes those too, since the player wants to try; only what
     * can't be copied at all is still refused.
     */
    fun find(all: List<SourceFile>, recipe: Recipe, request: BuildRequest, game: String, anyway: Boolean = false, read: (SourceFile, Long, Int) -> ByteArray): LocalBuild {
        val required = required(recipe)
        fun other(why: String) = OtherGameException("This doesn't look like $game, or it's another version: $why. Choose the folder the game is installed in, or a zip of it.")
        val wanted = wanted(recipe)
        val globs = wanted.map(DataPlacer::globToRegex)
        val root = findRoot(all.map { it.path }, required.map { placed(it, wanted, globs) }, recipe.data.rootMarker, game)
            ?: (if (anyway && recipe.data.rootMarker == null) onlyFolder(all) else null)
            ?: throw other(if (required.size == 1) "it has no ${required[0]}" else "${recipe.name} needs ${required.joinToString()}, and too few of those are there")
        fun inPicked(f: SourceFile) = if (root.isEmpty()) f else f.copy(path = "$root/${f.path}")
        val below = if (root.isEmpty()) all else all.filter { it.path.startsWith("$root/") }.map { it.copy(path = it.path.drop(root.length + 1)) }
        val left = recipe.data.exclude.map(DataPlacer::globToRegex)
        val files = below.filter { f -> globs.any { it.matches(f.path) } && left.none { it.matches(f.path) } }
        files.groupBy { it.path.lowercase() }.values.firstOrNull { it.size > 1 }?.let { same ->
            throw IOException("${same[0].path} and ${same[1].path} differ only in upper and lower case, and Android keeps one of them")
        }
        if (anyway && files.isEmpty()) throw other("none of the files ${recipe.name} uses are there")
        files.firstOrNull { it.size < 0 }?.let {
            throw IOException("Android can't tell how big ${it.path} is. Copy the folder to this device first, then choose the copy.")
        }
        val names = files.mapTo(HashSet()) { it.path.lowercase() }
        // Every GameMaker game has a data.win, so that name alone says nothing.
        val maker = files.firstOrNull { it.path.equals(GameMakerFile.NAME, ignoreCase = true) }?.let { f ->
            GameMakerFile.read { at, size -> read(inPicked(f), at, size) }
        }
        maker?.title.let { title ->
            if (!anyway && title != null && (listOfNotNull(game, recipe.game) + recipe.aliases).none { Catalog.sameGame(it, title) }) {
                throw OtherGameException("This isn't $game: its files say it's $title. Choose the folder $game is installed in.")
            }
        }
        val found = inspect(below, recipe.unity?.dataDir) { f, n -> read(inPicked(f), 0, n) }.copy(
            gameMaker = maker,
            framework = if (!recipe.dotNetRunner) null else files.filter { '/' !in it.path }.associateBy { it.path }.let { top ->
                DotNetFile.framework(top.keys.toList()) { name -> DotNetFile.read { at, size -> read(inPicked(top.getValue(name)), at, size) } }
            },
        )
        if (!anyway) try {
            BuildCheck.requirePlatform(found, request, game)
            recipe.unity?.let { BuildCheck.requireUnity(found, it.player.version, it.il2cpp != null, game) }
            if (recipe.gameMakerRunner) BuildCheck.requireBytecode(found, game)
            BuildCheck.requirePortable(found, game)
        } catch (e: WrongBuildException) {
            throw WrongBuildException(e.message!!.replace("Your download was kept.", "Your files weren't changed."))
        }
        return LocalBuild(root, files, required.filterNot { has(names, it) }, found)
    }

    /** The folder everything in [all] is in, for a game whose own folder can't be told. */
    private fun onlyFolder(all: List<SourceFile>): String {
        val tops = all.mapTo(HashSet()) { it.path.substringBefore('/', "") }
        return tops.singleOrNull().orEmpty()
    }

    /** Whether [build] has the code [recipe] was tested with; see [Recipe.tested]. [open] opens a file of the picked folder by its path there. */
    fun tested(recipe: Recipe, build: LocalBuild, open: (String) -> java.io.InputStream, step: () -> Unit = {}): Boolean? {
        val files = build.files.associateBy { it.path }
        return BuildCheck.testedBy(recipe.tested, build.files.map { dev.porthub.builds.FileEntry(it.path, it.size) }) { path, kind ->
            files[path]?.let { f -> open(build.source(f)).use { BuildCheck.hash(it, kind, step) } }
        }
    }

    /**
     * Where [required] is in the game's folder. Some recipes name a file without the folder their globs take it from:
     * "stage.tbl" with "data/&#42;&#42;" is data/stage.tbl.
     */
    internal fun placed(required: String, wanted: List<String>, globs: List<Regex>): String {
        fun taken(path: String) = globs.any { it.matches(path) || it.matches("$path/x") }
        if (taken(required)) return required
        return wanted.map { it.substringBefore('*').substringBeforeLast('/', "") }.filter { it.isNotEmpty() }
            .map { "$it/$required" }.firstOrNull(::taken) ?: required
    }

    /** The same rule as [DataPlacer.planFiles]: a required name may be a folder, and may be deeper. */
    private fun has(names: Set<String>, required: String): Boolean {
        val r = required.lowercase()
        return r in names || names.any { it.endsWith("/$r") || it.startsWith("$r/") || "/$r/" in it }
    }

    /**
     * The folder of [paths] that is the game: the shallowest that holds everything in [required], so picking the folder
     * around the game works too. Null when none holds more than half of it. With [marker], only folders that hold that count.
     */
    fun findRoot(paths: List<String>, required: List<String>, marker: String?, game: String): String? {
        val entries = HashSet<String>()
        // Lower case -> as it's written. A folder is known by the files in it.
        val folders = LinkedHashMap<String, String>().apply { put("", "") }
        for (path in paths) {
            entries += path.lowercase()
            var end = path.indexOf('/')
            var depth = 0
            while (end >= 0) {
                val folder = path.substring(0, end)
                entries += folder.lowercase()
                if (++depth <= ROOT_DEPTH) folders.putIfAbsent(folder.lowercase(), folder)
                end = path.indexOf('/', end + 1)
            }
        }
        fun holds(folder: String, name: String) = (if (folder.isEmpty()) name else "$folder/$name").lowercase() in entries
        fun depth(folder: String) = if (folder.isEmpty()) 0 else folder.count { it == '/' } + 1
        val roots = folders.values.filter { marker == null || holds(it, marker) }
        val whole = roots.filter { f -> required.all { holds(f, it) } }
        if (whole.isNotEmpty()) {
            val top = whole.minOf(::depth)
            val first = whole.filter { depth(it) == top }
            if (first.size > 1) throw WrongBuildException(
                "This folder has more than one copy of $game: ${first.joinToString()}. Choose the one to use.",
            )
            return first.single()
        }
        // Some recipes name a file without the folder it's in, which then has to be the picked folder's own game.
        val top = roots.minByOrNull(::depth) ?: return null
        val prefix = if (top.isEmpty()) "" else top.lowercase() + "/"
        val names = entries.filterTo(HashSet()) { it.startsWith(prefix) }.mapTo(HashSet()) { it.removePrefix(prefix) }
        if (required.all { has(names, it) }) return top
        // Not all there: the folder with the most of it, so the player can be told what's missing. Names such as "Data" are in
        // many games, so a few of them don't make it this one.
        return roots.map { f -> f to required.count { holds(f, it) } }.filter { it.second * 2 > required.size }
            .sortedWith(compareByDescending<Pair<String, Int>> { it.second }.thenBy { depth(it.first) }).firstOrNull()?.first
    }

    /** What [BuildInspector.inspect] tells of a download, from only the starts of the files. */
    private fun inspect(files: List<SourceFile>, dataDir: String?, head: (SourceFile, Int) -> ByteArray): BuildInspection {
        fun depth(f: SourceFile) = f.path.count { it == '/' } + 1
        val platforms = files.filter { depth(it) <= PROGRAM_DEPTH && BuildInspector.mayBeProgram(it.path.substringAfterLast('/')) && it.size != 0L }
            .sortedBy(::depth).take(MAX_PROGRAMS)
            .mapNotNullTo(mutableSetOf()) { BuildInspector.executable(head(it, 4096))?.platform }
        if (dataDir == null) return BuildInspection(platforms)
        val data = dataDir.lowercase()
        val byName = files.associateBy { it.path.lowercase() }
        val unity = BuildInspector.VERSION_FILES.firstNotNullOfOrNull { name ->
            byName["$data/${name.lowercase()}"]?.let { BuildInspector.unityVersion(head(it, 128)) }
        }
        val il2cpp = when {
            byName.keys.any { it.startsWith("$data/il2cpp_data/") } -> true
            byName.keys.any { it.startsWith("$data/managed/") } -> false
            else -> null
        }
        return BuildInspection(platforms, unity, il2cpp)
    }

    /** Checks a [name] a folder lists before it becomes part of a path on the device. */
    fun safeName(name: String): String {
        if ('/' in name || '\\' in name || BuildPaths.normalize(name) != name) throw IOException("The folder has a file with an unsafe name: $name")
        return name
    }
}
