package com.opencheps.util;

import android.content.Context;
import android.content.SharedPreferences;

public class Prefs {

    private static final String FILE = "opencheps";
    public  static final String KEY_USER_SIDE = "user_side";
    public  static final String KEY_THINK_MS  = "think_ms";
    public  static final String KEY_MULTIPV   = "multipv";
    public  static final String KEY_START_FEN = "start_fen";
    /** "stockfish" (default) | "carballo" */
    public  static final String KEY_ENGINE    = "engine";
    /** keep analysing after the first arrow and update it when something better is found */
    public  static final String KEY_DEEPEN    = "deepen";
    /** game speed profile: "bullet" | "blitz" | "classic" (see Pace) */
    public  static final String KEY_PACE      = "pace";

    public static final String ENGINE_STOCKFISH = "stockfish";
    public static final String ENGINE_CARBALLO  = "carballo";

    public static SharedPreferences get(Context c) {
        return c.getSharedPreferences(FILE, Context.MODE_PRIVATE);
    }

    public static String userSide(Context c) {
        return get(c).getString(KEY_USER_SIDE, "w");
    }

    public static void setUserSide(Context c, String side) {
        get(c).edit().putString(KEY_USER_SIDE, side).apply();
    }

    public static int thinkMs(Context c) { return get(c).getInt(KEY_THINK_MS, 1500); }
    /** Locked: only the single best move is ever shown (the setting was removed from the UI). */
    public static int multiPv(Context c) { return 1; }

    /** Position (FEN) the user typed / pasted to start from mid-game; "" = none pending. */
    public static String startFen(Context c) { return get(c).getString(KEY_START_FEN, ""); }

    public static void setStartFen(Context c, String fen) {
        get(c).edit().putString(KEY_START_FEN, fen == null ? "" : fen.trim()).apply();
    }

    /** The engine the user picked. (An old "builtin" setting from earlier versions means Carballo.) */
    public static String engine(Context c) {
        String e = get(c).getString(KEY_ENGINE, ENGINE_STOCKFISH);
        return ENGINE_CARBALLO.equals(e) || "builtin".equals(e) ? ENGINE_CARBALLO : ENGINE_STOCKFISH;
    }

    public static void setEngine(Context c, String engine) {
        get(c).edit().putString(KEY_ENGINE, ENGINE_CARBALLO.equals(engine) ? ENGINE_CARBALLO : ENGINE_STOCKFISH).apply();
    }

    public static boolean deepen(Context c) { return get(c).getBoolean(KEY_DEEPEN, true); }
    public static void setDeepen(Context c, boolean on) { get(c).edit().putBoolean(KEY_DEEPEN, on).apply(); }

    public static String pace(Context c) { return Pace.of(get(c).getString(KEY_PACE, "classic")).id; }
    public static void setPace(Context c, String id) { get(c).edit().putString(KEY_PACE, Pace.of(id).id).apply(); }
}
