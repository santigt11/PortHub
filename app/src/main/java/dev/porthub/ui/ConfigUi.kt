package dev.porthub.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import dev.porthub.ports.ConfigChoice
import dev.porthub.ports.ConfigFile
import dev.porthub.ports.ConfigOption
import dev.porthub.ports.ModOption
import java.io.File

/** Settings a recipe names in the game's own files. */
@Composable
internal fun ConfigOptions(options: List<Pair<ConfigOption, ConfigFile>>, error: String?, onSet: (File, ConfigChoice) -> Unit) {
    if (options.isEmpty()) return
    FlatRows(options.map { (o, file) ->
        {
            val now = file.choice(o)
            Picker(o.name, o.choices.map { it.label }, o.choices.indexOf(now), { onSet(file.file, o.choices[it]) }) { open -> SettingRow(o.name, now?.label ?: "Custom", onClick = open) }
        }
    })
    if (error != null) Text(error, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
    Text("Close the game before you change these. They're kept in the game's own file.", style = MaterialTheme.typography.bodySmall, color = PanelColors.subtle)
}

/** More than this many at once would be slow, and nobody reads that far. */
private const val SHOWN = 60

/** Everything in the game's config files: one section at a time, or what matches a search. */
@Composable
internal fun ConfigDialog(files: List<ConfigFile>, changed: (File) -> Boolean, error: String?, onSet: (File, ModOption, String) -> Unit, onRestore: (File) -> Unit, onDone: () -> Unit) = PanelDialog(onDone) {
    var path by rememberSaveable { mutableStateOf<String?>(null) }
    val file = files.firstOrNull { it.file.path == path } ?: files.firstOrNull()
    Text("Config files", style = MaterialTheme.typography.titleLarge)
    if (file == null) Text("There are no config files here any more.") else {
        val sections = remember(file) { file.options.map(::section).distinct() }
        var chosen by rememberSaveable(file.file.path) { mutableStateOf(sections.first()) }
        var search by rememberSaveable(file.file.path) { mutableStateOf("") }
        Text("The game's own settings. A wrong value can stop it from starting; you can put the original back here. Close the game first. Some ports ignore parts of these files or write them again when they start.",
            style = MaterialTheme.typography.bodySmall, color = PanelColors.subtle)
        if (error != null) Text(error, color = MaterialTheme.colorScheme.error)
        // Two folders can have files of the same name.
        val names = files.map { f -> if (files.count { it.file.name == f.file.name } > 1) "${f.file.parentFile?.name}/${f.file.name}" else f.file.name }
        val at = files.indexOf(file)
        if (files.size > 1) Picker("File", names, at, { path = files[it].file.path }) { open -> SettingRow("File", names[at], onClick = open) }
        else Text(names[at], fontWeight = FontWeight.Bold)
        OutlinedTextField(search, { search = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Search, like width or shadow") })
        val section = chosen.takeIf { it in sections } ?: sections.first()
        val words = search.trim()
        if (words.isEmpty() && sections.size > 1) Picker("Section", sections, sections.indexOf(section), { chosen = sections[it] }) { open -> SettingRow("Section", section, onClick = open) }
        val found = file.options.filter { if (words.isEmpty()) section(it) == section else it.path.any { p -> p.contains(words, ignoreCase = true) } || it.name.contains(words, ignoreCase = true) }
        for (o in found.take(SHOWN)) key(file.file.path, o.path) { OptionEditor(o, if (words.isEmpty() && o.path.size > 1) o.path.drop(1).joinToString(" › ") else o.path.joinToString(" › ")) { onSet(file.file, o, it) } }
        if (found.isEmpty()) Text("Nothing matches.", color = PanelColors.subtle)
        if (found.size > SHOWN) Text("${found.size - SHOWN} more. Search to find them.", color = PanelColors.subtle)
        if (changed(file.file)) PanelButton("Put the original file back", { onRestore(file.file) })
    }
    PanelButton("Done", onDone)
}

private fun section(o: ModOption) = if (o.path.size > 1) o.path.first() else "General settings"
