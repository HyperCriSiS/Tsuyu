package rikka.shizuku.server;

import android.os.RemoteException;
import android.os.SystemClock;

import java.util.function.IntConsumer;
import java.util.function.IntPredicate;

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

    /**
     * The last process of the app has ended. The binder an app attaches with is its own choice and may live on in
     * another process, so "Only this time" does not rely on it.
     *
     * @param alive whether a process with this PID still belongs to the app
     */
    void onAppEnded(int uid, IntPredicate alive) {
        boolean ended = false;
        for (ClientRecord record : findClients(uid)) {
            if (!alive.test(record.pid)) {
                ended |= record.allowed;
                removeClient(record);
            }
        }
        if (ended && !hasAccess(uid)) {
            LOGGER.i("the access of uid %d has ended with its last process", uid);
            onAccessEnded.accept(uid);
        }
    }

    private boolean hasAccess(int uid) {
        ShizukuConfig.PackageEntry entry = getConfigManager().find(uid);
        return (entry != null && entry.isAllowed()) || timedGrants.isActive(uid, SystemClock.elapsedRealtime())
                || findClients(uid).stream().anyMatch(record -> record.allowed);
    }
}
