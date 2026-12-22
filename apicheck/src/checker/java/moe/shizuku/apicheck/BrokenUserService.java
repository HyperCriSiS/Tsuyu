package moe.shizuku.apicheck;

import android.os.Binder;

/** A user service that never comes up. */
public class BrokenUserService extends Binder {

    public BrokenUserService() {
        throw new IllegalStateException("broken on purpose");
    }
}
