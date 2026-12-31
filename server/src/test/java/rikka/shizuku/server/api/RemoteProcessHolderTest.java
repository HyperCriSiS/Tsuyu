package rikka.shizuku.server.api;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import android.os.IBinder;

import org.junit.Test;

import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.NoSuchElementException;

public class RemoteProcessHolderTest {

    private static final class Command extends Process {

        boolean ended;
        boolean destroyed;

        @Override
        public int exitValue() {
            if (!ended) throw new IllegalThreadStateException();
            return 0;
        }

        @Override
        public void destroy() {
            destroyed = true;
        }

        @Override
        public int waitFor() {
            return 0;
        }

        @Override
        public OutputStream getOutputStream() {
            return null;
        }

        @Override
        public InputStream getInputStream() {
            return null;
        }

        @Override
        public InputStream getErrorStream() {
            return null;
        }
    }

    private final List<IBinder.DeathRecipient> links = new ArrayList<>();
    private boolean ownerDead;
    private final IBinder owner = (IBinder) Proxy.newProxyInstance(IBinder.class.getClassLoader(),
            new Class<?>[]{IBinder.class}, (proxy, method, args) -> {
                if (method.getName().equals("linkToDeath")) {
                    links.add((IBinder.DeathRecipient) args[0]);
                } else if (method.getName().equals("unlinkToDeath")) {
                    if (ownerDead) throw new NoSuchElementException();
                    return links.remove(args[0]);
                }
                return null;
            });

    private Command start() {
        Command command = new Command();
        new RemoteProcessHolder(command, owner, -1);
        return command;
    }

    @Test
    public void aCommandThatEndedIsNotKeptForItsOwner() {
        for (int i = 0; i < 100; i++) start().ended = true;
        assertEquals(1, links.size());
    }

    @Test
    public void aCommandThatRunsEndsWithItsOwner() {
        Command running = start();
        Command ended = start();
        ended.ended = true;
        Command last = start();
        assertEquals(2, links.size());
        for (IBinder.DeathRecipient link : links) link.binderDied();
        assertTrue(running.destroyed && last.destroyed && !ended.destroyed);
    }

    @Test
    public void anOwnerThatJustDiedKeepsNoOtherFromStarting() {
        start().ended = true;
        ownerDead = true;
        start();
        assertEquals(2, links.size());
    }
}
