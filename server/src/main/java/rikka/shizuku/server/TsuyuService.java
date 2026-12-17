package rikka.shizuku.server;

import android.os.Build;
import android.os.Bundle;

import java.util.ArrayList;

import moe.shizuku.server.BuildConfig;
import moe.shizuku.server.ITsuyuService;
import rikka.shizuku.TsuyuConstants;

/** The Tsuyu extension of the Shizuku API. One binder for all apps, so every call checks its caller. */
final class TsuyuService extends ITsuyuService.Stub {

    private final ShizukuService service;

    TsuyuService(ShizukuService service) {
        this.service = service;
    }

    @Override
    public Bundle getCapabilities() {
        service.enforceTsuyu("getCapabilities");
        Bundle res = new Bundle();
        res.putInt(TsuyuConstants.CAPABILITY_API_VERSION, TsuyuConstants.API_VERSION);
        res.putInt(TsuyuConstants.CAPABILITY_SDK, Build.VERSION.SDK_INT);
        res.putInt(TsuyuConstants.CAPABILITY_SERVER_BUILD, BuildConfig.MANAGER_VERSION_CODE);
        res.putStringArrayList(TsuyuConstants.CAPABILITY_OPS, new ArrayList<>());
        res.putIntArray(TsuyuConstants.CAPABILITY_EVENTS, new int[0]);
        return res;
    }
}
