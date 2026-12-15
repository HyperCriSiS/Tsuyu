package rikka.shizuku.server.util;

import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.lang.reflect.InvocationTargetException;

public class Android17CompatTest {

    @Test
    public void reflectedSecurityExceptionStaysOne() {
        SecurityException cause = new SecurityException("no GRANT_RUNTIME_PERMISSIONS");
        assertSame(cause, Android17Compat.unchecked(new InvocationTargetException(cause)));
    }

    @Test
    public void checkedFailureIsWrapped() {
        Exception cause = new Exception("dead");
        RuntimeException res = Android17Compat.unchecked(new InvocationTargetException(cause));
        assertTrue(res instanceof IllegalStateException);
        assertSame(cause, res.getCause());

        NoSuchMethodException missing = new NoSuchMethodException();
        assertSame(missing, Android17Compat.unchecked(missing).getCause());
    }
}
