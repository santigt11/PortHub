package dev.porthub.saves

/**
 * Where a game's saves stand, for showing without opening anything. [at]: the last sync that finished, 0 if none did.
 * [extra]: save files only this device has, which a sync can't send. [cloudSeen]: the cloud was looked at too; without
 * it, only this device's side is known. [canUpload]: PortHub can send this port's saves. [store]: whose cloud
 * it is. [reason]: said instead of the usual.
 */
data class SaveStatus(
    val kind: Kind, val at: Long = 0, val extra: Int = 0, val cloudSeen: Boolean = false, val canUpload: Boolean = true, val reason: String = "",
    val store: String = "Steam",
) {
    /** [label]: short enough for a game's cover. [urgent]: the player has something to do or decide. */
    enum class Kind(val label: String, val urgent: Boolean = false) {
        SYNCED("Saves synced"),
        LOCAL_ONLY("Saves only here"),
        NOT_SYNCED("Saves not synced"),
        CHANGED("Changes not synced", true),
        CLOUD_NEWER("Newer in the cloud", true),
        CONFLICT("Save conflict", true),
        CUT_OFF("Sync was cut off", true),
        /** The port keeps its saves to itself (Hades), so changes only show during a sync. */
        UNSEEN("Saves synced before"),
        SIGNED_OUT("Signed out"),
        NO_ACCESS("No file access"),
        NOT_SET_UP("Not set up yet"),
        UNSUPPORTED("Saves can't sync"),
    }

    val label get() = if (kind == Kind.SIGNED_OUT) "$store signed out" else kind.label

    val detail: String get() = reason.ifEmpty { when (kind) {
        Kind.SYNCED -> if (cloudSeen) "The saves here match $store Cloud." else "No changes on this device since the last sync."
        Kind.LOCAL_ONLY -> if (cloudSeen) "$store Cloud has no saves for this port." else "These saves have never been synced."
        Kind.NOT_SYNCED -> if (cloudSeen) "$store Cloud has no saves for this port." else "No sync has finished on this device."
        Kind.CHANGED -> "The saves here changed since the last sync." + if (canUpload) "" else " Sending them to $store isn't ready for this game yet."
        Kind.CLOUD_NEWER -> if (at == 0L) "$store Cloud has saves that aren't on this device." else "$store Cloud changed since the last sync."
        Kind.CONFLICT -> if (at == 0L) "The saves here and in $store Cloud differ. Sync to choose which to keep." else "Both copies changed. Sync to choose which to keep."
        Kind.CUT_OFF -> "The last sync didn't finish. Sync again; your saves are put back first."
        Kind.UNSEEN -> "This port's saves can only be compared during a sync."
        Kind.SIGNED_OUT -> "Sign in to $store to see and sync these saves."
        Kind.NO_ACCESS -> "PortHub needs All files access to reach the saves."
        Kind.NOT_SET_UP -> "Can sync with $store Cloud once the game is set up."
        Kind.UNSUPPORTED -> ""
    } } + when (extra) { 0 -> ""; 1 -> " 1 save file is only on this device."; else -> " $extra save files are only on this device." }
}
