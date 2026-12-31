package rikka.shizuku.server;

import android.system.Os;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;

/**
 * Helpers for stopping the server when idle. Idle means that no app called the server for the whole
 * timeout and that there is neither a user service nor a live remote process.
 */
final class IdleStop {

    /** While a user service or a remote process lives, the server looks again this often at most. */
    static final long BUSY_CHECK_MS = 5 * 60 * 1000;

    /** How long the manager of each user gets to hear of the end. */
    static final long TELL_TIMEOUT_MS = 5000;

    /** Set while the server is about to exit: it hands out its binder no more. */
    static volatile boolean stopping;

    private IdleStop() {
    }

    /**
     * @param lastActivity when an app last called the server or it was last seen busy
     * @return milliseconds until the next look, or 0 when the server was idle for the whole timeout and stops
     */
    static long delay(long timeoutMs, boolean busy, long lastActivity, long now) {
        return busy ? Math.min(timeoutMs, BUSY_CHECK_MS) : Math.max(0, lastActivity + timeoutMs - now);
    }

    /** Whether a /proc/pid/stat line belongs to a child of the parent that has not exited. */
    static boolean isLiveChild(String stat, int parent) {
        // The process name stands in parentheses and may contain anything. State and parent follow it.
        String[] fields = stat.substring(stat.lastIndexOf(')') + 1).trim().split(" ");
        return fields.length > 1 && !fields[0].equals("Z") && fields[1].equals(String.valueOf(parent));
    }

    /** Remote processes, including the shells of rish, are children of the server. */
    static boolean hasLiveChildren() {
        int self = Os.getpid();
        File[] dirs = new File("/proc").listFiles();
        if (dirs == null) {
            return false;
        }
        for (File dir : dirs) {
            if (!Character.isDigit(dir.getName().charAt(0))) {
                continue;
            }
            try (BufferedReader reader = new BufferedReader(new FileReader(new File(dir, "stat")))) {
                String stat = reader.readLine();
                if (stat != null && isLiveChild(stat, self)) {
                    return true;
                }
            } catch (Exception e) {
                // The process is gone or not readable, so it is not ours
            }
        }
        return false;
    }
}
