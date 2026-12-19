package rikka.shizuku.server.util;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

import org.junit.Test;

import java.lang.reflect.Method;
import java.util.List;

public class UsersCompatTest {

    @SuppressWarnings("unused")
    public interface Android18 {
        List<String> getUsers(boolean excludeDying);
        List<String> getUsers(String name);
        List<String> getProfiles(boolean enabledOnly);
    }

    public interface Without {
        List<String> getUsers(int flags);
    }

    @Test
    public void theMethodWithOnlySwitchesIsFound() throws Exception {
        Method method = UsersCompat.find(Android18.class);
        assertEquals("getUsers", method.getName());
        assertArrayEquals(new Class<?>[]{boolean.class}, method.getParameterTypes());
        assertArrayEquals(new Object[]{true}, UsersCompat.arguments(method));
    }

    @Test
    public void anUnknownFormIsNotGuessed() {
        assertThrows(NoSuchMethodException.class, () -> UsersCompat.find(Without.class));
    }
}
