package rikka.shizuku.server;

import static rikka.shizuku.server.ServerConstants.PERMISSION;

import android.Manifest;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.content.pm.SigningInfo;
import android.os.Build;
import android.os.SystemClock;
import android.system.Os;
import android.util.AtomicFile;

import androidx.annotation.Nullable;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.FileReader;
import java.io.IOException;
import java.io.StringReader;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import kotlin.collections.ArraysKt;
import rikka.hidden.compat.PackageManagerApis;
import rikka.shizuku.server.util.Android17Compat;
import rikka.shizuku.server.util.InstalledPackagesCompat;
import rikka.shizuku.server.util.UserHandleCompat;
import rikka.shizuku.server.ktx.HandlerKt;
import rikka.shizuku.server.util.UsersCompat;

public class ShizukuConfigManager extends ConfigManager implements TimedGrants.Store {

    private static final Gson GSON_OUT = new GsonBuilder()
            .setVersion(ShizukuConfig.LATEST_VERSION)
            .create();

    private static final long WRITE_DELAY = 10 * 1000;

    /** The time of the last look for unused grants, by both clocks. */
    private long checkedAt = System.currentTimeMillis();
    private long checkedElapsed = SystemClock.elapsedRealtime();

    private static final File FILE = new File("/data/user_de/0/com.android.shell/shizuku.json");
    private static final AtomicFile ATOMIC_FILE = new AtomicFile(FILE);

    public static ShizukuConfig load() {
        String content;
        try {
            content = new String(ATOMIC_FILE.readFully());
        } catch (IOException e) {
            // An existing file that can't be read is not a first start.
            if (ATOMIC_FILE.getBaseFile().exists()) {
                LOGGER.w("can't read config %s, running without it: %s", FILE, e);
                return ShizukuConfig.notLoaded();
            }
            LOGGER.i("no existing config file " + ATOMIC_FILE.getBaseFile() + "; starting empty");
            // Not version 0: that would take over every runtime permission as a grant without limits, and an app
            // that may clear data could remove the file.
            return ShizukuConfig.empty();
        }

        ShizukuConfig config = ShizukuConfig.parse(new StringReader(content));
        if (config != null) return config;

        LOGGER.w("damaged config %s, starting empty", FILE);
        return ShizukuConfig.inPlaceOf(FILE);
    }

    public static void write(String json) {
        synchronized (ATOMIC_FILE) {
            FileOutputStream stream;
            try {
                stream = ATOMIC_FILE.startWrite();
            } catch (IOException e) {
                LOGGER.w("failed to write state: " + e);
                return;
            }

            makePrivateToShell(stream);
            try {
                stream.write(json.getBytes());

                ATOMIC_FILE.finishWrite(stream);
                LOGGER.v("config saved");
            } catch (Throwable tr) {
                LOGGER.w(tr, "can't save %s, restoring backup.", ATOMIC_FILE.getBaseFile());
                ATOMIC_FILE.failWrite(stream);
            }
        }
    }

    /**
     * The umask of the starting shell decides the default mode. A root server hands the file to shell, so a
     * later adb start can still read the grants. Failing here must not cost the write.
     */
    private static void makePrivateToShell(FileOutputStream stream) {
        try {
            Os.fchmod(stream.getFD(), 0600);
            if (Os.getuid() == 0) Os.fchown(stream.getFD(), 2000, 2000);
        } catch (Throwable tr) {
            LOGGER.w(tr, "can't restrict %s", ATOMIC_FILE.getBaseFile());
        }
    }

    private final Runnable mWriteRunner = new Runnable() {

        @Override
        public void run() {
            // Binder threads change config, so serialize under the lock but keep the slow write outside it.
            String json;
            synchronized (ShizukuConfigManager.this) {
                // An unread file is never replaced: changes stay in memory, the next start reads it again.
                if (!config.loaded) return;
                config.lastSeen = System.currentTimeMillis();
                json = GSON_OUT.toJson(config);
            }
            write(json);
        }
    };

    private final ShizukuConfig config;

    /** The UIDs with access that this server has seen with the runtime permission. */
    private final Set<Integer> heldPermission = ConcurrentHashMap.newKeySet();

    public ShizukuConfigManager() {
        this.config = load();

        // A file left by an older root server may be unreadable for shell; hand it over once.
        if (Os.getuid() == 0) {
            try {
                Os.chown(FILE.getPath(), 2000, 2000);
                Os.chmod(FILE.getPath(), 0600);
            } catch (Throwable ignored) {
            }
        }

        boolean changed = false;

        if (config.packages == null) {
            config.packages = new ArrayList<>();
            changed = true;
        }

        List<Integer> users = UsersCompat.readUserIds();
        for (ShizukuConfig.PackageEntry entry : new ArrayList<>(config.packages)) {
            if (entry.packages == null) {
                entry.packages = new ArrayList<>();
            }

            if (RemovedApps.isStale(entry.uid, entry.packages, users, RemovedApps.packages(entry.uid))) {
                LOGGER.i("remove config for uid %d since its app is gone", entry.uid);
                config.packages.remove(entry);
                changed = true;
                continue;
            }

            final int rawSize = entry.packages.size();
            Set<String> s = new LinkedHashSet<>(entry.packages);
            entry.packages.clear();
            entry.packages.addAll(s);
            final int shrunkSize = entry.packages.size();
            if (shrunkSize < rawSize) {
                LOGGER.w("entry.packages has duplicate! Shrunk. (%d -> %d)", rawSize, shrunkSize);
            }
        }

        boolean checkReliable = isPermissionCheckReliable();
        // Without a reliable check nothing can be adopted, so the next start tries again.
        boolean adopt = config.version < ShizukuConfig.LATEST_VERSION && checkReliable;
        // An app missed by a failed query would lose its grant, so only a complete run ends the adoption.
        boolean complete = true;
        for (int userId : config.loaded ? UsersCompat.getUserIds() : Collections.<Integer>emptyList()) {
            List<PackageInfo> installed = InstalledPackagesCompat.getInstalledPackagesNoThrow(PackageManager.GET_PERMISSIONS, userId);
            // Every user has packages, so an empty list is a failed query.
            complete &= !installed.isEmpty();
            for (PackageInfo pi : installed) {
                if (pi == null
                        || pi.applicationInfo == null
                        || pi.requestedPermissions == null
                        || !ArraysKt.contains(pi.requestedPermissions, PERMISSION)) {
                    continue;
                }

                int uid = pi.applicationInfo.uid;
                boolean allowed;
                try {
                    allowed = Android17Compat.checkPermission(PERMISSION, uid) == PackageManager.PERMISSION_GRANTED;
                } catch (Throwable e) {
                    LOGGER.w("checkPermission");
                    complete = false;
                    continue;
                }

                List<String> packages = new ArrayList<>();
                packages.add(pi.packageName);

                ShizukuConfig.PackageEntry entry = findLocked(uid);
                int stored = entry == null ? 0 : entry.flags & GrantSync.MASK;
                int values = GrantSync.flags(stored, allowed, checkReliable, adopt);
                if (allowed && (values & ConfigManager.FLAG_ALLOWED) == 0) {
                    // Without a file on a first start no app has the permission yet.
                    config.grantsLost |= config.startedEmpty;
                    LOGGER.w("revoke the runtime permission of %s (uid %d): it was not granted in the manager", pi.packageName, uid);
                    try {
                        Android17Compat.revokeRuntimePermission(pi.packageName, PERMISSION, userId);
                    } catch (Throwable tr) {
                        LOGGER.w(tr, "revokeRuntimePermission");
                    }
                }

                if (allowed && (values & ConfigManager.FLAG_ALLOWED) != 0) {
                    heldPermission.add(uid);
                }
                // Without a decision there is no entry: the app is new, also with the UID of one that was here before.
                if (entry != null || values != 0) {
                    updateLocked(uid, packages, GrantSync.MASK, values);
                    changed = true;
                }
            }
        }

        if (adopt && complete) {
            LOGGER.i("config version %d: adopted the runtime permission grants", config.version);
            config.version = ShizukuConfig.LATEST_VERSION;
            changed = true;
        }

        // The time the server did not run does not count for unused grants. The write that follows
        // in any case notes that it runs again.
        long now = System.currentTimeMillis();
        for (ShizukuConfig.PackageEntry entry : config.packages) {
            entry.lastUsed = UnusedGrants.afterDowntime(entry.lastUsed, config.lastSeen, now);
        }
        scheduleWriteLocked();
    }

    private static final String BOOT_ID = readBootId();

    /** The id the kernel makes up at every boot, null if it can't be read. Then no timed grant is restored. */
    @Nullable
    private static String readBootId() {
        try (BufferedReader reader = new BufferedReader(new FileReader("/proc/sys/kernel/random/boot_id"))) {
            return reader.readLine();
        } catch (Throwable tr) {
            LOGGER.w(tr, "can't read the boot id");
            return null;
        }
    }

    /**
     * The timed grants the last server left that still last, by UID with their deadline. A grant is dropped
     * if the app is no longer signed as it was when the grant was given.
     */
    synchronized Map<Integer, Long> restoreTimedGrants() {
        Map<Integer, Long> res = new HashMap<>();
        List<ShizukuConfig.TimedEntry> stored = config.timed == null ? new ArrayList<>() : config.timed;
        config.timed = new ArrayList<>();
        long nowElapsed = SystemClock.elapsedRealtime();
        long nowWall = System.currentTimeMillis();
        for (ShizukuConfig.TimedEntry entry : stored) {
            long deadline = TimedGrants.restoredDeadline(config.bootId, BOOT_ID, entry.elapsed, entry.wall, nowElapsed, nowWall);
            Set<String> current = new LinkedHashSet<>();
            if (deadline <= 0 || entry.signers == null || !readSigners(entry.uid, current, new LinkedHashSet<>())
                    || SignerCheck.check(entry.signers, current, Collections.emptySet()) != SignerCheck.Result.MATCH) {
                LOGGER.i("the timed grant for uid %d does not continue", entry.uid);
                continue;
            }
            entry.elapsed = deadline;
            config.timed.add(entry);
            res.put(entry.uid, deadline);
        }
        config.bootId = BOOT_ID;
        writeNow();
        // Commands outlive the server that ran them, but not the access of their app, which ended meanwhile or with that
        // server. Without the file nobody knows who has access. The manager runs commands too, like the one that
        // started this server.
        ApplicationInfo manager = ShizukuService.getManagerApplicationInfo();
        if (config.loaded && manager != null) {
            UserServiceProcesses.killClients(uid -> {
                ShizukuConfig.PackageEntry entry = find(uid);
                return UserHandleCompat.getAppId(uid) != manager.uid && !res.containsKey(uid) && (entry == null || !entry.isAllowed());
            });
        }
        return res;
    }

    @Override
    public synchronized void putTimed(int uid, long deadline) {
        config.timed.removeIf(entry -> entry.uid == uid);
        ShizukuConfig.TimedEntry entry = new ShizukuConfig.TimedEntry();
        entry.uid = uid;
        entry.elapsed = deadline;
        entry.wall = System.currentTimeMillis() + deadline - SystemClock.elapsedRealtime();
        // Without signers the grant is not restored.
        Set<String> current = new LinkedHashSet<>();
        entry.signers = readSigners(uid, current, new LinkedHashSet<>()) ? new ArrayList<>(current) : null;
        config.timed.add(entry);
        writeNow();
    }

    /** Written at once: a grant that ended or was revoked must not come back with the next start. */
    @Override
    public synchronized void removeTimed(int uid) {
        if (config.timed.removeIf(entry -> entry.uid == uid)) {
            writeNow();
        }
    }

    public synchronized boolean getBlockRequests() {
        return config.blockRequests;
    }

    public synchronized void setBlockRequests(boolean block) {
        if (config.blockRequests != block) {
            config.blockRequests = block;
            writeNow();
        }
    }

    private void writeNow() {
        HandlerKt.getWorkerHandler().removeCallbacks(mWriteRunner);
        HandlerKt.getWorkerHandler().post(mWriteRunner);
    }

    /** Writes what is pending right away, for the moment before the server exits. */
    public void flush() {
        HandlerKt.getWorkerHandler().removeCallbacks(mWriteRunner);
        mWriteRunner.run();
    }

    // The manager always holds INTERNET, so a working check must report it as granted.
    private static boolean isPermissionCheckReliable() {
        try {
            ApplicationInfo ai = ShizukuService.getManagerApplicationInfo();
            return ai != null && Android17Compat.checkPermission(Manifest.permission.INTERNET, ai.uid) == PackageManager.PERMISSION_GRANTED;
        } catch (Throwable e) {
            return false;
        }
    }

    /** Whether apps lost their access with the file, which the manager has not been told yet. */
    synchronized boolean isGrantsLost() {
        return config.grantsLost;
    }

    synchronized void setGrantsLost(boolean lost) {
        config.grantsLost = lost;
        scheduleWriteLocked();
    }

    private void scheduleWriteLocked() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            if (HandlerKt.getWorkerHandler().hasCallbacks(mWriteRunner)) {
                return;
            }
        } else {
            HandlerKt.getWorkerHandler().removeCallbacks(mWriteRunner);
        }
        HandlerKt.getWorkerHandler().postDelayed(mWriteRunner, WRITE_DELAY);
    }

    private ShizukuConfig.PackageEntry findLocked(int uid) {
        for (ShizukuConfig.PackageEntry entry : config.packages) {
            if (uid == entry.uid) {
                return entry;
            }
        }
        return null;
    }

    @Nullable
    public ShizukuConfig.PackageEntry find(int uid) {
        synchronized (this) {
            ShizukuConfig.PackageEntry entry = findLocked(uid);
            if (entry != null && entry.isAllowed() && !verifySignersLocked(entry)) {
                return null;
            }
            return entry;
        }
    }

    /** The entry as it is stored, without a look at the signers. For the scopes, which are read on every call. */
    @Nullable
    public synchronized ShizukuConfig.PackageEntry peek(int uid) {
        return findLocked(uid);
    }

    /**
     * Stores what the user left to the app. Written at once: a limit must not get lost.
     *
     * @param packages the packages of the UID, for an app that has no entry yet
     * @param scopes   null for all
     * @param services null for all
     * @return false if the limit holds only until the server stops: a file that could not be read is never replaced
     */
    public synchronized boolean setScopes(int uid, List<String> packages, @Nullable Integer scopes, @Nullable List<String> services) {
        ShizukuConfig.PackageEntry entry = findLocked(uid);
        if (entry == null) {
            entry = new ShizukuConfig.PackageEntry(uid, 0);
            config.packages.add(entry);
        }
        entry.addPackages(packages);
        entry.scopes = scopes;
        entry.services = services;
        writeNow();
        return config.loaded;
    }

    /**
     * A grant belongs to the signing certificate it was given to. An app with the same UID or package name
     * but another signer loses the grant and is asked again.
     *
     * @return false if the entry was removed
     */
    private boolean verifySignersLocked(ShizukuConfig.PackageEntry entry) {
        Set<String> current = new LinkedHashSet<>();
        Set<String> history = new LinkedHashSet<>();
        if (!readSigners(entry.uid, current, history)) {
            // Never drop a grant because the package manager did not answer.
            LOGGER.w("can't read the signers for uid %d, keeping the grant unchecked", entry.uid);
            return true;
        }

        switch (SignerCheck.check(entry.signers, current, history)) {
            case MATCH:
                return true;
            case ADOPT:
                entry.signers = new ArrayList<>(current);
                scheduleWriteLocked();
                return true;
            default:
                // Also take the runtime permission back, so that none is left without a grant.
                LOGGER.w("remove the grant for uid %d since the signing certificate changed", entry.uid);
                int userId = UserHandleCompat.getUserId(entry.uid);
                for (String packageName : PackageManagerApis.getPackagesForUidNoThrow(entry.uid)) {
                    try {
                        Android17Compat.revokeRuntimePermission(packageName, PERMISSION, userId);
                    } catch (Throwable tr) {
                        LOGGER.w(tr, "revokeRuntimePermission");
                    }
                }
                removeLocked(entry.uid);
                return false;
        }
    }

    /**
     * Collects the SHA-256 digests of the current signers and of the signing certificate history of all
     * packages of the UID.
     *
     * @return false if they could not be read completely
     */
    @SuppressWarnings("deprecation")
    private static boolean readSigners(int uid, Set<String> current, Set<String> history) {
        try {
            List<String> packages = PackageManagerApis.getPackagesForUidNoThrow(uid);
            if (packages.isEmpty()) {
                return false;
            }
            boolean atLeast28 = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P;
            int flags = atLeast28 ? PackageManager.GET_SIGNING_CERTIFICATES : PackageManager.GET_SIGNATURES;
            MessageDigest sha256 = MessageDigest.getInstance("SHA-256");

            for (String packageName : packages) {
                PackageInfo pi = Android17Compat.getPackageInfo(packageName, flags, UserHandleCompat.getUserId(uid));
                if (pi == null) {
                    return false;
                }
                Signature[] signers;
                Signature[] past = null;
                if (atLeast28) {
                    SigningInfo si = pi.signingInfo;
                    if (si == null) {
                        return false;
                    }
                    signers = si.getApkContentsSigners();
                    if (!si.hasMultipleSigners()) {
                        past = si.getSigningCertificateHistory();
                    }
                } else {
                    signers = pi.signatures;
                }
                if (signers == null || signers.length == 0) {
                    return false;
                }
                for (Signature signature : signers) {
                    current.add(hex(sha256.digest(signature.toByteArray())));
                }
                if (past != null) {
                    for (Signature signature : past) {
                        history.add(hex(sha256.digest(signature.toByteArray())));
                    }
                }
            }
            return true;
        } catch (Throwable tr) {
            LOGGER.w(tr, "readSigners");
            return false;
        }
    }

    private static String hex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(String.format("%02x", b));
        }
        return sb.toString();
    }

    private void updateLocked(int uid, List<String> packages, int mask, int values) {
        ShizukuConfig.PackageEntry entry = findLocked(uid);
        int oldFlags = entry == null ? 0 : entry.flags;
        if (entry == null) {
            entry = new ShizukuConfig.PackageEntry(uid, mask & values);
            config.packages.add(entry);
        } else {
            int newValue = (entry.flags & ~mask) | (mask & values);
            if (newValue == entry.flags) {
                // A second package of a shared UID comes with the flags the first one stored.
                if (entry.addPackages(packages)) {
                    scheduleWriteLocked();
                }
                return;
            }
            entry.flags = newValue;
        }
        if ((mask & ConfigManager.MASK_PERMISSION) != 0) {
            // Bind a changed grant to the current signers. If they can't be read, the first check adopts them.
            Set<String> current = new LinkedHashSet<>();
            entry.signers = entry.isAllowed() && readSigners(uid, current, new LinkedHashSet<>())
                    ? new ArrayList<>(current) : null;
            if (entry.isAllowed()) {
                // A new grant is not unused yet, whatever an earlier one left behind.
                entry.lastUsed = System.currentTimeMillis();
            }
        }
        entry.addPackages(packages);
        if (GrantSync.permissionChanged(oldFlags, entry.flags)) {
            // The runtime permission changes right away. If the server ended before a delayed write, the
            // next start would find a runtime permission without a stored grant and revoke it.
            writeNow();
        } else {
            scheduleWriteLocked();
        }
    }

    public void update(int uid, List<String> packages, int mask, int values) {
        synchronized (this) {
            updateLocked(uid, packages, mask, values);
        }
        if ((mask & ConfigManager.MASK_PERMISSION) == 0) {
            return;
        }
        heldPermission.remove(uid);
        try {
            if ((values & ConfigManager.FLAG_ALLOWED) != 0
                    && Android17Compat.checkPermission(PERMISSION, uid) == PackageManager.PERMISSION_GRANTED) {
                heldPermission.add(uid);
            }
        } catch (Throwable tr) {
            LOGGER.w(tr, "checkPermission");
        }
    }

    /** Whether the user took the runtime permission away in the settings of Android since this server has seen it. */
    boolean isRevokedInAndroid(int uid) {
        ShizukuConfig.PackageEntry entry = peek(uid);
        if (entry == null || !heldPermission.contains(uid)) {
            return false;
        }
        try {
            boolean granted = Android17Compat.checkPermission(PERMISSION, uid) == PackageManager.PERMISSION_GRANTED;
            return GrantSync.revokedInAndroid(entry.flags, true, granted, granted || isPermissionCheckReliable());
        } catch (Throwable tr) {
            // No answer is no no.
            LOGGER.w(tr, "checkPermission");
            return false;
        }
    }

    /** Stores when the UID last used its grant. The caller limits how often, the write is delayed. */
    public void markUsed(int uid, long now) {
        synchronized (this) {
            ShizukuConfig.PackageEntry entry = findLocked(uid);
            // Never back in time: a clock that is not set yet must not make a grant look unused.
            if (entry != null && entry.isAllowed() && now > entry.lastUsed) {
                entry.lastUsed = now;
                scheduleWriteLocked();
            }
        }
    }

    /** Stores when the UID really used its access, not only showed a sign of life. */
    void markUse(int uid, long now) {
        synchronized (this) {
            ShizukuConfig.PackageEntry entry = findLocked(uid);
            if (entry != null && now >= UnusedGrants.MIN_TIME) {
                entry.usedAt = now;
                scheduleWriteLocked();
            }
        }
        markUsed(uid, now);
    }

    /**
     * The UIDs whose grant was not used for the given days, none for 0. A grant without a time of its
     * last use, from before that was stored, starts counting now. Denied entries are left alone.
     * Every call ends in a write, which notes that the server still runs.
     */
    public List<Integer> unusedGrants(long now, int days) {
        List<Integer> res = new ArrayList<>();
        synchronized (this) {
            scheduleWriteLocked();
            long elapsed = SystemClock.elapsedRealtime();
            long jump = UnusedGrants.clockJump(checkedAt, checkedElapsed, now, elapsed);
            checkedAt = now;
            checkedElapsed = elapsed;
            for (ShizukuConfig.PackageEntry entry : config.packages) {
                if (jump > 0) entry.lastUsed = UnusedGrants.afterJump(entry.lastUsed, jump, now);
                if (!entry.isAllowed()) {
                    continue;
                }
                if (entry.lastUsed < UnusedGrants.MIN_TIME && now >= UnusedGrants.MIN_TIME) {
                    entry.lastUsed = now;
                } else if (UnusedGrants.isUnused(entry.lastUsed, now, days)) {
                    res.add(entry.uid);
                }
            }
        }
        return res;
    }

    /** The UIDs with an entry, whatever it says. */
    synchronized List<Integer> uids() {
        List<Integer> res = new ArrayList<>();
        for (ShizukuConfig.PackageEntry entry : config.packages) {
            res.add(entry.uid);
        }
        return res;
    }

    private void removeLocked(int uid) {
        ShizukuConfig.PackageEntry entry = findLocked(uid);
        if (entry == null) {
            return;
        }
        config.packages.remove(entry);
        // If the server ended before a delayed write, the next one would give the access to an app that got the same UID.
        writeNow();
    }

    public void remove(int uid) {
        synchronized (this) {
            removeLocked(uid);
        }
    }
}
