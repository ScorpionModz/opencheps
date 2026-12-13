package com.opencheps.util;

import android.app.ActivityManager;
import android.app.ApplicationExitInfo;
import android.content.Context;
import android.os.Build;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Why did Android end this app's process the last few times (Android 11+)? "LOW_MEMORY" means the
 * system killed it for memory; "CRASH" an exception; "USER_REQUESTED" a swipe / force-stop.
 * This is what tells a crash from a kill when "the overlay just disappears".
 */
public final class ExitReasons {
    private ExitReasons() {}

    public static String describe(Context c) {
        if (Build.VERSION.SDK_INT < 30) return "(exit reasons need Android 11+)\n";
        try {
            ActivityManager am = (ActivityManager) c.getSystemService(Context.ACTIVITY_SERVICE);
            List<ApplicationExitInfo> list = am.getHistoricalProcessExitReasons(c.getPackageName(), 0, 8);
            StringBuilder sb = new StringBuilder("Recent process exits (newest first):\n");
            SimpleDateFormat f = new SimpleDateFormat("MM-dd HH:mm:ss", Locale.US);
            for (ApplicationExitInfo i : list) {
                sb.append("  ").append(f.format(new Date(i.getTimestamp()))).append("  ")
                  .append(name(i.getReason())).append("  importance=").append(i.getImportance())
                  .append("  rss=").append(i.getRss() / 1024).append("MB")
                  .append("  ").append(i.getDescription() == null ? "" : i.getDescription()).append('\n');
            }
            if (list.isEmpty()) sb.append("  (none)\n");
            return sb.toString();
        } catch (Throwable t) {
            return "(could not read exit reasons: " + t + ")\n";
        }
    }

    /**
     * One plain-language line about the most recent time Android ended OpenCheps WHILE it was running
     * (not when it was an idle cached process, which is normal), or null. Shown on the main screen so
     * "the overlay just disappeared" has an answer without sending logs.
     */
    public static String summary(Context c) {
        if (Build.VERSION.SDK_INT < 30) return null;
        try {
            ActivityManager am = (ActivityManager) c.getSystemService(Context.ACTIVITY_SERVICE);
            List<ApplicationExitInfo> list = am.getHistoricalProcessExitReasons(c.getPackageName(), 0, 6);
            long now = System.currentTimeMillis();
            for (ApplicationExitInfo i : list) {
                long age = now - i.getTimestamp();
                if (age > 6L * 3600_000L) break;                       // only recent news
                if (i.getImportance() >= 400) continue;               // an idle cached process: harmless
                String why;
                switch (i.getReason()) {
                    case ApplicationExitInfo.REASON_LOW_MEMORY:
                        why = "Android closed OpenCheps to free memory"; break;
                    case ApplicationExitInfo.REASON_CRASH:
                    case ApplicationExitInfo.REASON_CRASH_NATIVE:
                        why = "OpenCheps crashed"; break;
                    case ApplicationExitInfo.REASON_ANR:
                        why = "OpenCheps stopped responding"; break;
                    case ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE:
                        why = "Android closed OpenCheps for using too many resources"; break;
                    case ApplicationExitInfo.REASON_SIGNALED:
                    case ApplicationExitInfo.REASON_USER_STOPPED:
                        why = "OpenCheps was force-closed by the system, a cleaner app or the battery saver"; break;
                    case ApplicationExitInfo.REASON_PERMISSION_CHANGE:
                        why = "OpenCheps was closed because a permission changed"; break;
                    default:
                        continue;                                      // normal exits
                }
                long min = Math.max(1, age / 60000L);
                String ago = min < 60 ? min + " min ago" : (min / 60) + " h ago";
                return why + " (" + ago + ").";
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private static String name(int r) {
        switch (r) {
            case ApplicationExitInfo.REASON_LOW_MEMORY: return "LOW_MEMORY (killed by Android for memory)";
            case ApplicationExitInfo.REASON_CRASH: return "CRASH (Java exception)";
            case ApplicationExitInfo.REASON_CRASH_NATIVE: return "CRASH_NATIVE";
            case ApplicationExitInfo.REASON_ANR: return "ANR (app not responding)";
            case ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE: return "EXCESSIVE_RESOURCE_USAGE";
            case ApplicationExitInfo.REASON_USER_REQUESTED: return "USER_REQUESTED";
            case ApplicationExitInfo.REASON_USER_STOPPED: return "USER_STOPPED";
            case ApplicationExitInfo.REASON_SIGNALED: return "SIGNALED (killed by signal)";
            case ApplicationExitInfo.REASON_DEPENDENCY_DIED: return "DEPENDENCY_DIED";
            case ApplicationExitInfo.REASON_PERMISSION_CHANGE: return "PERMISSION_CHANGE";
            case ApplicationExitInfo.REASON_EXIT_SELF: return "EXIT_SELF";
            case ApplicationExitInfo.REASON_INITIALIZATION_FAILURE: return "INITIALIZATION_FAILURE";
            default: return "OTHER(" + r + ")";
        }
    }
}
