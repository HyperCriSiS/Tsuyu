package rikka.shizuku.server;

import androidx.annotation.NonNull;

import com.google.gson.annotations.SerializedName;

import java.util.ArrayList;
import java.util.List;

public class ShizukuConfig {

    public static final int LATEST_VERSION = 3;

    /** 0 without a file. Before version 3 a runtime permission alone counted as a grant. */
    @SerializedName("version")
    public int version;

    @SerializedName("packages")
    public List<PackageEntry> packages = new ArrayList<>();

    /** When the file was last written, as wall clock time: about when the server last ran. 0 in older files. */
    @SerializedName("lastSeen")
    public long lastSeen;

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

        public PackageEntry(int uid, int flags) {
            this.uid = uid;
            this.flags = flags;
            this.packages = new ArrayList<>();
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

    public ShizukuConfig(@NonNull List<PackageEntry> packages) {
        this.version = LATEST_VERSION;
        this.packages = packages;
    }
}
