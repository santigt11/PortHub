package dev.porthub.device

/** The first-run guide's plain answer to "will this work here?". [fine] games have nothing known against them. */
data class DeviceVerdict(val good: Boolean, val title: String, val all: Int, val fine: Int, val doubtful: Int, val blocked: Int) {
    companion object {
        /** [fits]: how each game PortHub can set up fits this device. */
        fun of(fits: List<Fit>): DeviceVerdict {
            val all = fits.size
            val blocked = fits.count { it == Fit.BLOCKED }
            val doubtful = fits.count { it == Fit.LIMITED }
            val fine = all - blocked - doubtful
            val title = when {
                all == 0 -> "Your device is ready"
                fine == all -> "Your device suits every game"
                fine * 4 >= all * 3 -> "Your device suits most games"
                fine * 2 >= all -> "Your device suits many games"
                else -> "Your device suits some games"
            }
            return DeviceVerdict(fine * 2 >= all, title, all, fine, doubtful, blocked)
        }
    }
}
