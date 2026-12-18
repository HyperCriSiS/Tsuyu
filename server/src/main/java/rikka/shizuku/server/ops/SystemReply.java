package rikka.shizuku.server.ops;

import android.content.Intent;
import android.content.IntentSender;
import android.os.Binder;
import android.os.Parcel;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import rikka.shizuku.server.util.UserHandleCompat;

/**
 * The answer of the system to a call that reports back later, through a one-way interface of which
 * only the first method is used: IPackageDataObserver.onRemoveCompleted and IIntentSender.send.
 */
final class SystemReply extends Binder {

    static final String DATA_OBSERVER = "android.content.pm.IPackageDataObserver";
    static final String INTENT_SENDER = "android.content.IIntentSender";

    /** PackageInstaller.EXTRA_STATUS, and the value when there is none. */
    static final String EXTRA_STATUS = "android.content.pm.extra.STATUS";
    static final int STATUS_FAILURE = 1;

    private final String descriptor;
    private final CountDownLatch done = new CountDownLatch(1);
    private volatile int result = STATUS_FAILURE;

    SystemReply(String descriptor) {
        this.descriptor = descriptor;
        attachInterface(null, descriptor);
    }

    /**
     * What the system answered: for an observer 0 if it succeeded, for an intent sender the
     * PackageInstaller status. STATUS_FAILURE if there was no answer in time.
     */
    int await(long seconds) throws InterruptedException {
        return done.await(seconds, TimeUnit.SECONDS) ? result : STATUS_FAILURE;
    }

    /** This binder as the interface it stands for, to pass to the system. */
    Object asInterface() throws Exception {
        return HiddenMethod.asInterface(descriptor, this);
    }

    /** An IntentSender that delivers to this binder. */
    IntentSender asIntentSender() throws Exception {
        return IntentSender.class.getConstructor(Class.forName(INTENT_SENDER)).newInstance(asInterface());
    }

    /** onRemoveCompleted(String packageName, boolean succeeded) */
    static int readObserver(Parcel data) {
        data.readString();
        return data.readInt() != 0 ? 0 : STATUS_FAILURE;
    }

    /** send(int code, Intent intent, ...): the status is an extra of the intent. */
    static int readIntentSender(Parcel data) {
        data.readInt();
        Intent intent = data.readInt() != 0 ? Intent.CREATOR.createFromParcel(data) : null;
        return intent == null ? STATUS_FAILURE : intent.getIntExtra(EXTRA_STATUS, STATUS_FAILURE);
    }

    @Override
    protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) {
        // Only the system got this binder and only the system may answer.
        if (code != FIRST_CALL_TRANSACTION || UserHandleCompat.getAppId(Binder.getCallingUid()) != 1000) {
            return false;
        }
        if (done.getCount() == 0) {
            return true;
        }
        try {
            data.enforceInterface(descriptor);
            result = DATA_OBSERVER.equals(descriptor) ? readObserver(data) : readIntentSender(data);
        } catch (Throwable tr) {
            result = STATUS_FAILURE;
        }
        done.countDown();
        return true;
    }
}
