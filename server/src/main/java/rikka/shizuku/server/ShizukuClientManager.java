package rikka.shizuku.server;

import android.os.RemoteException;
import android.os.SystemClock;

import java.util.function.IntConsumer;

import moe.shizuku.server.IShizukuApplication;

public class ShizukuClientManager extends ClientManager<ShizukuConfigManager> {

    final TimedGrants timedGrants;
    private final IntConsumer onAccessEnded;

    /** @param onAccessEnded gets the UID of an app whose access has ended with its process, as after "Only this time" */
    public ShizukuClientManager(ShizukuConfigManager configManager, IntConsumer onAccessEnded) {
        super(configManager);
        timedGrants = new TimedGrants(configManager, configManager.restoreTimedGrants());
        this.onAccessEnded = onAccessEnded;
    }

    @Override
    public ClientRecord addClient(int uid, int pid, IShizukuApplication client, String packageName, int apiVersion) {
        ClientRecord clientRecord = super.addClient(uid, pid, client, packageName, apiVersion);
        if (clientRecord == null) {
            return null;
        }
        if (timedGrants.isActive(uid, SystemClock.elapsedRealtime())) {
            clientRecord.allowed = true;
        }
        try {
            // Runs after the one that removes the record.
            client.asBinder().linkToDeath(() -> {
                if (clientRecord.allowed && !hasAccess(uid)) {
                    LOGGER.i("the access of uid %d has ended with its process", uid);
                    onAccessEnded.accept(uid);
                }
            }, 0);
        } catch (RemoteException ignored) {
            // Ended before it was allowed anything.
        }
        return clientRecord;
    }

    private boolean hasAccess(int uid) {
        ShizukuConfig.PackageEntry entry = getConfigManager().find(uid);
        return (entry != null && entry.isAllowed()) || timedGrants.isActive(uid, SystemClock.elapsedRealtime())
                || findClients(uid).stream().anyMatch(record -> record.allowed);
    }
}
