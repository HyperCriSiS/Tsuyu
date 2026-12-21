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
            for (ActivityManager.RunningAppProcessInfo process : processes) {
                add(running, process.uid, process.pkgList);
            }
            // No process at all means the list was filtered for this caller.
            return running.isEmpty() ? null : running;
        } catch (Throwable tr) {
            return null;
        }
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
