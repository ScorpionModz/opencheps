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
