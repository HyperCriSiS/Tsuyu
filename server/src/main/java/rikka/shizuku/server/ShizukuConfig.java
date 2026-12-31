package rikka.shizuku.server;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.google.gson.Gson;
import com.google.gson.annotations.SerializedName;

import java.io.File;
import java.io.Reader;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

public class ShizukuConfig {

    public static final int LATEST_VERSION = 3;

    /** Before version 3 a runtime permission alone counted as a grant. */
    @SerializedName("version")
    public int version;

    @SerializedName("packages")
    public List<PackageEntry> packages = new ArrayList<>();

    /** When the file was last written, as wall clock time: about when the server last ran. 0 in older files. */
    @SerializedName("lastSeen")
    public long lastSeen;

    /** The boot the timed grants are from: their deadlines are times since boot. Null in older files. */
    @SerializedName("bootId")
    public String bootId;

    /** The timed grants that still last, so that they outlive a restart of the server. Null in older files. */
    @SerializedName("timed")
    public List<TimedEntry> timed;

    /** "Block new requests" of the manager, kept so that it holds from the start of the server on. False in older files. */
    @SerializedName("blockRequests")
    public boolean blockRequests;

    public static class TimedEntry {

        @SerializedName("uid")
        public int uid;

        /** The deadline as time since boot and as wall clock time. The earlier one counts. */
        @SerializedName("elapsed")
        public long elapsed;

        @SerializedName("wall")
        public long wall;

        /** SHA-256 digests of the signing certificates the grant was given to. */
        @SerializedName("signers")
        public List<String> signers;
    }

    /**
     * False while the file exists but could not be read. Then the start neither adopts nor revokes, and nothing
     * is written, so a transient error costs no grant.
     */
    transient boolean loaded = true;

    /** True if this stands in for a file that is gone or damaged, or if there never was one. */
    transient boolean startedEmpty;

    /** Whether apps lost their access with the file, which the manager has not been told yet. Stored: this server may end first. */
    @SerializedName("grantsLost")
    boolean grantsLost;

    static ShizukuConfig empty() {
        ShizukuConfig config = new ShizukuConfig(new ArrayList<>());
        config.startedEmpty = true;
        return config;
    }

    static ShizukuConfig notLoaded() {
        ShizukuConfig config = new ShizukuConfig(new ArrayList<>());
        config.loaded = false;
        return config;
    }

    public static class PackageEntry extends ConfigPackageEntry {

        @SerializedName("uid")
        public final int uid;

        @SerializedName("flags")
        public int flags;

        @SerializedName("packages")
        public List<String> packages;

        /** SHA-256 digests of the signing certificates the grant was given to. Null in older files. */
        @SerializedName("signers")
        public List<String> signers;

        /** When the grant was given or last used, as wall clock time. 0 in older files. */
        @SerializedName("lastUsed")
        public long lastUsed;

        /**
         * When the app really last used its access, as wall clock time, to show it. 0 if it never did or in older
         * files. {@link #lastUsed} does not say it: a new grant sets that one, and the time the server is down moves it.
         */
        @SerializedName("usedAt")
        public long usedAt;

        /** The {@link Scopes} the user left to the app. Null for all, as in older files. */
        @SerializedName("scopes")
        public Integer scopes;

        /** The interfaces of the system services the app may call. Null or empty for all, as in older files. */
        @SerializedName("services")
        public List<String> services;

        public PackageEntry(int uid, int flags) {
            this.uid = uid;
            this.flags = flags;
            this.packages = new ArrayList<>();
        }

        /** Adds the packages the entry does not list yet. Returns whether there was one. */
        boolean addPackages(@Nullable List<String> names) {
            boolean added = false;
            if (names != null) {
                for (String name : names) {
                    if (!packages.contains(name)) {
                        packages.add(name);
                        added = true;
                    }
                }
            }
            return added;
        }

        @Override
        public boolean isAllowed() {
            return (flags & ConfigManager.FLAG_ALLOWED) != 0;
        }

        @Override
        public boolean isDenied() {
            return (flags & ConfigManager.FLAG_DENIED) != 0;
        }
    }

    public ShizukuConfig() {
    }

    /** Reads a stored config. Null if it is damaged or empty, which is not the same as no file. */
    @Nullable
    static ShizukuConfig parse(Reader reader) {
        try {
            ShizukuConfig config = new Gson().fromJson(reader, ShizukuConfig.class);
            if (config != null) config.dropEmptyEntries();
            return config;
        } catch (Throwable tr) {
            return null;
        }
    }

    /** An empty entry would end every start of the server, and says nothing. */
    private void dropEmptyEntries() {
        if (timed != null) {
            timed.removeIf(Objects::isNull);
            for (TimedEntry entry : timed) dropEmpty(entry.signers);
        }
        if (packages == null) return;
        packages.removeIf(Objects::isNull);
        for (PackageEntry entry : packages) {
            dropEmpty(entry.packages);
            dropEmpty(entry.signers);
            dropEmpty(entry.services);
        }
    }

    private static void dropEmpty(@Nullable List<String> list) {
        if (list != null) list.removeIf(Objects::isNull);
    }

    /**
     * What to go on with in place of a damaged file. The file goes aside, so that what the user allows from now on is
     * stored again. Of the latest version: an older one would take over every runtime permission as a grant.
     */
    static ShizukuConfig inPlaceOf(File damaged) {
        File aside = new File(damaged.getPath() + ".damaged");
        aside.delete();
        damaged.renameTo(aside);
        ShizukuConfig config = empty();
        // Unlike a file that is not there, this one held what the user had chosen.
        config.grantsLost = true;
        return config;
    }

    public ShizukuConfig(@NonNull List<PackageEntry> packages) {
        this.version = LATEST_VERSION;
        this.packages = packages;
    }
}
