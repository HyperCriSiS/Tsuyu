package rikka.shizuku.server;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

import java.lang.reflect.Field;

public class ServerConstantsTest {

    private static int generated(String name) throws Exception {
        Field field = Class.forName("moe.shizuku.server.IShizukuService$Stub").getDeclaredField(name);
        field.setAccessible(true);
        return field.getInt(null);
    }

    @Test
    public void transactionCodesMatchTheGeneratedOnes() throws Exception {
        assertEquals(generated("TRANSACTION_newProcess"), ServerConstants.TRANSACTION_newProcess);
        assertEquals(generated("TRANSACTION_addUserService"), ServerConstants.TRANSACTION_addUserService);
        assertEquals(generated("TRANSACTION_setSystemProperty"), ServerConstants.TRANSACTION_setSystemProperty);
        assertEquals(generated("TRANSACTION_attachApplication"), ServerConstants.TRANSACTION_attachApplication);
        assertEquals(8, ServerConstants.TRANSACTION_newProcess);
        assertEquals(12, ServerConstants.TRANSACTION_addUserService);
        assertEquals(18, ServerConstants.TRANSACTION_attachApplication);
    }
}
