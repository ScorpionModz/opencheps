package com.opencheps.util;

import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.Date;
import java.util.Locale;

/**
 * Small in-memory event log (last ~400 lines) so a problem can be diagnosed from what really
 * happened on the phone: board found / lost, moves followed, re-syncs, engine answers, errors.
 * The main screen has a "Share debug log" button.
 */
public final class DebugLog {
    private static final int MAX = 400;
    private static final ArrayDeque<String> lines = new ArrayDeque<>();
    private static final SimpleDateFormat FMT = new SimpleDateFormat("HH:mm:ss.SSS", Locale.US);
    private static String last = "";

    private DebugLog() {}

    public static synchronized void add(String msg) {
        if (msg == null || msg.equals(last)) return;          // collapse repeats
        last = msg;
        if (lines.size() >= MAX) lines.removeFirst();
        lines.addLast(FMT.format(new Date()) + "  " + msg);
    }

    public static synchronized String dump() {
        StringBuilder sb = new StringBuilder("OpenCheps debug log\n");
        for (String l : lines) sb.append(l).append('\n');
        return sb.toString();
    }

    public static synchronized void clear() { lines.clear(); last = ""; }
}
