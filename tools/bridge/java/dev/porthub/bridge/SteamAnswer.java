package dev.porthub.bridge;

import android.content.Context;

/**
 * What Steam said to PortHub about the player's account and this game. Some games close unless Steam is running. For those PortHub is signed
 * in to Steam instead, asks whether the account may use the game, and passes the answer on (BridgeProvider's "steam"). It's never assumed:
 * without a yes from Steam, the game is told that Steam isn't there.
 */
public final class SteamAnswer {
    private static final String FILE = "porthub_steam";
    /** How long a yes holds while PortHub can't ask again, for playing offline. */
    static final long HOLDS_MS = 30L * 24 * 60 * 60 * 1000;

    private SteamAnswer() { }

    /** The app on Steam this game asks about ("steamApp" in porthub.properties), or 0: it doesn't need Steam. */
    public static int needed(Context c) { return number(BridgeProvider.property(c, "steamApp")); }

    /** [needed], when Steam has confirmed it. Otherwise 0. */
    public static int confirmed(Context c) {
        int app = needed(c);
        return app != 0 && holds(Starts.line(c, FILE, 0), app, System.currentTimeMillis()) ? app : 0;
    }

    /** Steam was asked and said no, or nobody is signed in to it. */
    public static boolean refused(Context c) { return Starts.line(c, FILE, 0).equals("no"); }

    /** What to tell the player when the game needs Steam and it hasn't confirmed it. */
    public static String why(Context c) {
        return refused(c)
            ? "Steam didn't confirm that your account has this game. Sign in to Steam in PortHub with the account that has it, then press Play there."
            : "This game only runs when Steam confirms that you have it. Go online, sign in to Steam in PortHub, then press Play there. After that it also runs offline, for 30 days.";
    }

    static void keep(Context c, int app, boolean owned) {
        if (app == 0 || app != needed(c)) throw new IllegalArgumentException("Not this game");
        Starts.write(c, FILE, owned ? app + " " + System.currentTimeMillis() : "no");
    }

    static boolean holds(String kept, int app, long now) {
        String[] parts = kept.split(" ");
        if (parts.length != 2 || number(parts[0]) != app) return false;
        try {
            long age = now - Long.parseLong(parts[1]);
            return age >= 0 && age < HOLDS_MS;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    private static int number(String s) {
        try { return s == null ? 0 : Integer.parseInt(s); } catch (NumberFormatException e) { return 0; }
    }
}
