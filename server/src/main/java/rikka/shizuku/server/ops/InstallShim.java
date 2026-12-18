package rikka.shizuku.server.ops;

import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.content.pm.VersionedPackage;
import android.os.Build;
import android.os.ParcelFileDescriptor;

import java.io.FileInputStream;
import java.io.InputStream;
import java.io.OutputStream;

/** Installing and removing apps through the package installer of the system, as "pm install" and "pm uninstall". */
public final class InstallShim {

    private static final String PACKAGE_MANAGER = "android.content.pm.IPackageManager";
    private static final String INSTALLER = "android.content.pm.IPackageInstaller";
    private static final String SESSION = "android.content.pm.IPackageInstallerSession";

    static final HiddenMethod GET_INSTALLER = new HiddenMethod("package", PACKAGE_MANAGER, "getPackageInstaller", "");

    /** Android 11 added the attribution tag of the installer. */
    public static final HiddenMethod CREATE_SESSION = new HiddenMethod(null, INSTALLER,
            "createSession", "SessionParams,String,String,int", "SessionParams,String,int");

    static final HiddenMethod OPEN_SESSION = new HiddenMethod(null, INSTALLER, "openSession", "int");

    static final HiddenMethod ABANDON_SESSION = new HiddenMethod(null, INSTALLER, "abandonSession", "int");


    /** Android 8 takes the package with its version. */
    public static final HiddenMethod UNINSTALL = new HiddenMethod(null, INSTALLER,
            "uninstall", "VersionedPackage,String,int,IntentSender,int", "String,String,int,IntentSender,int");

    /** PackageManager.INSTALL_REPLACE_EXISTING, which "pm install" sets and the installer leaves out for the shell. */
    static final int INSTALL_REPLACE_EXISTING = 0x2;

    /** PackageManager.DELETE_KEEP_DATA */
    static final int DELETE_KEEP_DATA = 0x1;

    /** PackageManager.DELETE_SYSTEM_APP: an app of the system is removed for the user only, as "pm uninstall --user" does. */
    static final int DELETE_SYSTEM_APP = 0x4;

    /** How long an install or uninstall may take before the call gives up waiting. */
    static final int TIMEOUT_SECONDS = 300;

    private InstallShim() {
    }

    private static Object installer() throws Exception {
        return GET_INSTALLER.call();
    }

    /**
     * Installs or updates the package from its APK files. The installer of record is the given app.
     *
     * @return a PackageInstaller status
     */
    public static int install(String packageName, ParcelFileDescriptor[] apks, String installer, int userId) throws Exception {
        PackageInstaller.SessionParams params = new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        // The system refuses files of another package, so no app can replace one it did not name.
        params.setAppPackageName(packageName);
        if (Build.VERSION.SDK_INT >= 26) {
            params.setInstallReason(PackageManager.INSTALL_REASON_USER);
        }
        PackageInstaller.SessionParams.class.getField("installFlags").setInt(params,
                PackageInstaller.SessionParams.class.getField("installFlags").getInt(params) | INSTALL_REPLACE_EXISTING);

        Object packageInstaller = installer();
        int id = (Integer) (CREATE_SESSION.variant() == 0
                ? CREATE_SESSION.callOn(packageInstaller, params, installer, null, userId)
                : CREATE_SESSION.callOn(packageInstaller, params, installer, userId));
        boolean committed = false;
        try {
            // The public session speaks the protocol of the stream the system hands out for writing.
            try (PackageInstaller.Session session = PackageInstaller.Session.class.getConstructor(Class.forName(SESSION))
                    .newInstance(OPEN_SESSION.callOn(packageInstaller, id))) {
                for (int i = 0; i < apks.length; i++) {
                    long size = apks[i].getStatSize();
                    try (InputStream in = new FileInputStream(apks[i].getFileDescriptor());
                         OutputStream out = session.openWrite(i + ".apk", 0, size)) {
                        byte[] buffer = new byte[65536];
                        // A file can grow while it is read: no more than its size when it was checked.
                        for (long left = size; left > 0; ) {
                            int n = in.read(buffer, 0, (int) Math.min(buffer.length, left));
                            if (n <= 0) break;
                            out.write(buffer, 0, n);
                            left -= n;
                        }
                        session.fsync(out);
                    }
                }
                SystemReply reply = new SystemReply(SystemReply.INTENT_SENDER);
                session.commit(reply.asIntentSender());
                committed = true;
                return reply.await(TIMEOUT_SECONDS);
            }
        } finally {
            if (!committed) {
                try {
                    ABANDON_SESSION.callOn(packageInstaller, id);
                } catch (Throwable ignored) {
                }
            }
        }
    }

    /**
     * Removes the package for the user, as "pm uninstall --user" does.
     *
     * @return a PackageInstaller status
     */
    public static int uninstall(String packageName, boolean keepData, boolean systemApp, int userId) throws Exception {
        SystemReply reply = new SystemReply(SystemReply.INTENT_SENDER);
        Object target = Build.VERSION.SDK_INT >= 26 && UNINSTALL.variant() == 0
                ? new VersionedPackage(packageName, -1 /* PackageManager.VERSION_CODE_HIGHEST */) : packageName;
        UNINSTALL.callOn(installer(), target, PackageShim.caller(), (keepData ? DELETE_KEEP_DATA : 0) | (systemApp ? DELETE_SYSTEM_APP : 0), reply.asIntentSender(), userId);
        return reply.await(TIMEOUT_SECONDS);
    }
}
