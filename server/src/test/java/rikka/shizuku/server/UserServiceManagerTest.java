package rikka.shizuku.server;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.content.pm.ApplicationInfo;

import org.junit.Test;

/** Whose user services a debugger may open. */
public class UserServiceManagerTest {

    @Test
    public void onlyAnAppThatIsDebuggableItselfHasServicesForADebugger() {
        ApplicationInfo app = new ApplicationInfo();
        assertFalse(UserServiceManager.isDebuggable(app));
        app.flags = ApplicationInfo.FLAG_DEBUGGABLE | ApplicationInfo.FLAG_INSTALLED;
        assertTrue(UserServiceManager.isDebuggable(app));
    }
}
