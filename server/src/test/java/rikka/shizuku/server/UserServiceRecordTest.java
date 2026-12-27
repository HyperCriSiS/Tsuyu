package rikka.shizuku.server;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

/** What a client that binds a user service finds. */
public class UserServiceRecordTest {

    @Test
    public void aServiceThatDiedIsDeadAlsoBeforeItsRecordGoes() {
        assertEquals(UserServiceRecord.State.DEAD, UserServiceRecord.state(true, false, true));
        assertEquals(UserServiceRecord.State.DEAD, UserServiceRecord.state(true, false, false));
    }

    @Test
    public void aServiceIsStartedOnlyOnceUntilItsProcessAnswers() {
        assertEquals(UserServiceRecord.State.DEAD, UserServiceRecord.state(false, false, false));
        assertEquals(UserServiceRecord.State.STARTING, UserServiceRecord.state(false, false, true));
        assertEquals(UserServiceRecord.State.ALIVE, UserServiceRecord.state(true, true, true));
    }
}
