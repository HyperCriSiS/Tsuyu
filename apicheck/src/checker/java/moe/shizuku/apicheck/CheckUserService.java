package moe.shizuku.apicheck;

import android.os.Binder;
import android.os.IBinder;
import android.os.Parcel;
import android.os.Process;
import android.os.RemoteException;
import android.os.SystemClock;

import java.util.Scanner;

/** The user service of the checker. It tells its process ID, runs commands and leaves when the server asks it to. */
public class CheckUserService extends Binder {

    private static final int TRANSACTION_PID = FIRST_CALL_TRANSACTION;
    private static final int TRANSACTION_RUN = FIRST_CALL_TRANSACTION + 1;
    private static final int TRANSACTION_DESTROY = 16777115;
    private static final long COMMAND_TIME_MS = 10_000;

    public CheckUserService() {
        attachInterface(null, CheckUserService.class.getName());
    }

    /** The process ID of the service, -1 if it does not answer. */
    static int pid(IBinder service) {
        try {
            return Integer.parseInt(call(service, TRANSACTION_PID, null));
        } catch (Exception e) {
            return -1;
        }
    }

    /** What a shell command prints, errors included. */
    static String run(IBinder service, String command) throws RemoteException {
        return call(service, TRANSACTION_RUN, command);
    }

    private static String call(IBinder service, int code, String argument) throws RemoteException {
        if (service == null) throw new RemoteException("no user service");
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeString(argument);
            service.transact(code, data, reply, 0);
            return String.valueOf(reply.readString());
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    @Override
    protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) throws RemoteException {
        if (code == TRANSACTION_PID) {
            reply.writeString(String.valueOf(Process.myPid()));
            return true;
        }
        if (code == TRANSACTION_RUN) {
            reply.writeString(run(data.readString()));
            return true;
        }
        if (code == TRANSACTION_DESTROY) System.exit(0);
        return super.onTransact(code, data, reply, flags);
    }

    private static String run(String command) {
        try {
            java.lang.Process process = new ProcessBuilder("sh", "-c", command).redirectErrorStream(true).start();
            // A command that hangs must not keep the test from its end.
            new Thread(() -> {
                SystemClock.sleep(COMMAND_TIME_MS);
                process.destroy();
            }).start();
            Scanner output = new Scanner(process.getInputStream()).useDelimiter("\\A");
            return output.hasNext() ? output.next().trim() : "";
        } catch (Exception e) {
            return e.toString();
        }
    }
}
