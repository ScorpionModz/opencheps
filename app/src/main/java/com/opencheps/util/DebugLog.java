package com.opencheps.util;

import java.io.File;
import java.io.FileWriter;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.Date;
import java.util.Locale;

/**
 * Small event log (last ~400 lines) so a problem can be diagnosed from what really happened on
 * the phone: board found / lost, moves followed, re-syncs, engine answers, errors, crashes and why
 * the service stopped. It is also written to a file, so it SURVIVES the process being killed or
 * crashing (the in-memory log alone is lost exactly when it is needed).
 * The main screen has a "Share debug log" button.
 */
public final class DebugLog {
    private static final int MAX = 400;
    private static final long MAX_FILE_BYTES = 96 * 1024;
    private static final ArrayDeque<String> lines = new ArrayDeque<>();
    private static final SimpleDateFormat FMT = new SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US);
    private static String last = "";
    private static File file;

    private DebugLog() {}

    /** Call once at process start (Application.onCreate): loads the previous run's tail from disk. */
    public static synchronized void init(File dir) {
        if (file != null) return;
        file = new File(dir, "debug.log");
        try {
            if (file.exists()) {
                java.io.BufferedReader r = new java.io.BufferedReader(new java.io.FileReader(file));
                String l;
                while ((l = r.readLine()) != null) { if (lines.size() >= MAX) lines.removeFirst(); lines.addLast(l); }
                r.close();
            }
        } catch (Exception ignored) {}
        addLocked("---- process started ----");
    }

    public static synchronized void add(String msg) {
        if (msg == null || msg.equals(last)) return;          // collapse repeats
        last = msg;
        addLocked(msg);
    }

    private static void addLocked(String msg) {
        String line = FMT.format(new Date()) + "  " + msg.replace('\n', ' ');
        if (lines.size() >= MAX) lines.removeFirst();
        lines.addLast(line);
        if (file == null) return;
        try {
            if (file.length() > MAX_FILE_BYTES) {              // keep the file small: rewrite from memory
                FileWriter w = new FileWriter(file, false);
                for (String l : lines) w.write(l + "\n");
                w.close();
            } else {
                FileWriter w = new FileWriter(file, true);
                w.write(line + "\n");
                w.close();
            }
        } catch (IOException ignored) {}
    }

    /** An uncaught exception: record it before the process dies. */
    public static synchronized void crash(Thread t, Throwable e) {
        StringWriter sw = new StringWriter();
        e.printStackTrace(new PrintWriter(sw));
        String trace = sw.toString();
        if (trace.length() > 1800) trace = trace.substring(0, 1800);
        last = "";
        addLocked("CRASH in thread '" + (t == null ? "?" : t.getName()) + "': " + trace);
    }

    public static synchronized String dump() {
        StringBuilder sb = new StringBuilder("OpenCheps debug log\n");
        for (String l : lines) sb.append(l).append('\n');
        return sb.toString();
    }

    public static synchronized void clear() {
        lines.clear(); last = "";
        if (file != null) { try { new FileWriter(file, false).close(); } catch (IOException ignored) {} }
    }
}
