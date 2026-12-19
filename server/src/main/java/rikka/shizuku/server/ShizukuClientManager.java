package rikka.shizuku.server;

import android.os.SystemClock;

import moe.shizuku.server.IShizukuApplication;

public class ShizukuClientManager extends ClientManager<ShizukuConfigManager> {

    final TimedGrants timedGrants;

    public ShizukuClientManager(ShizukuConfigManager configManager) {
        super(configManager);
        timedGrants = new TimedGrants(configManager, configManager.restoreTimedGrants());
    }

    @Override
    public ClientRecord addClient(int uid, int pid, IShizukuApplication client, String packageName, int apiVersion) {
        ClientRecord clientRecord = super.addClient(uid, pid, client, packageName, apiVersion);
        if (clientRecord != null && timedGrants.isActive(uid, SystemClock.elapsedRealtime())) {
            clientRecord.allowed = true;
        }
        return clientRecord;
    }
}
