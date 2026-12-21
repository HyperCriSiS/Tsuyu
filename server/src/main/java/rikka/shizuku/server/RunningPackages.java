package rikka.shizuku.server;

import android.app.ActivityManager;
import android.os.ServiceManager;

import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import rikka.shizuku.server.ops.HiddenMethod;

/**
 * The packages that have a running process, by user. Sending the binder goes through the provider of
 * an app, which starts the app if it does not run, so at server start only these get it. An app that
 * starts later gets the binder from {@link BinderSender}.
 */
final class RunningPackages {

    private RunningPackages() {
    }

    /** @return null if the system does not tell, which callers take as "every package runs" */
    @SuppressWarnings("unchecked")
    static Map<Integer, Set<String>> get() {
        try {
            Object am = HiddenMethod.asInterface("android.app.IActivityManager", ServiceManager.getService("activity"));
            List<ActivityManager.RunningAppProcessInfo> processes =
                    (List<ActivityManager.RunningAppProcessInfo>) am.getClass().getMethod("getRunningAppProcesses").invoke(am);
            Map<Integer, Set<String>> running = new HashMap<>();
            boolean complete = false;
            for (ActivityManager.RunningAppProcessInfo process : processes) {
                add(running, process.uid, process.pkgList);
                complete |= isApp(process.uid);
            }
            // Without a single app the list was filtered down to the processes of this caller.
            return complete ? running : null;
        } catch (Throwable tr) {
            return null;
        }
    }

    /** Whether the uid belongs to an installed app, in any user, and not to the system or the shell. */
    static boolean isApp(int uid) {
        return uid % 100000 >= 10000;
    }

    static void add(Map<Integer, Set<String>> running, int uid, String[] packages) {
        if (packages != null) {
            running.computeIfAbsent(uid / 100000, userId -> new HashSet<>()).addAll(Arrays.asList(packages));
        }
    }

    static boolean contains(Map<Integer, Set<String>> running, String packageName, int userId) {
        if (running == null) {
            return true;
        }
        Set<String> packages = running.get(userId);
        return packages != null && packages.contains(packageName);
    }
}
