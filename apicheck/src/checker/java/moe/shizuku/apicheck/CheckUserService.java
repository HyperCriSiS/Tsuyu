package moe.shizuku.apicheck;

import android.os.Binder;
import android.os.Parcel;
import android.os.Process;
import android.os.RemoteException;

/** The user service of the checker. It tells its process ID and leaves when the server asks it to. */
public class CheckUserService extends Binder {

    static final int TRANSACTION_PID = FIRST_CALL_TRANSACTION;
    private static final int TRANSACTION_DESTROY = 16777115;

    public CheckUserService() {
        attachInterface(null, CheckUserService.class.getName());
    }

    @Override
    protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) throws RemoteException {
        if (code == TRANSACTION_PID) {
            reply.writeInt(Process.myPid());
            return true;
        }
        if (code == TRANSACTION_DESTROY) System.exit(0);
        return super.onTransact(code, data, reply, flags);
    }
}
