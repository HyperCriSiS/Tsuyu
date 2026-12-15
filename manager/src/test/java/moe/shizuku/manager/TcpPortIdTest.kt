package moe.shizuku.manager

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class TcpPortIdTest {

    @Test
    fun thePortOpenAtThatMomentIsTheOneToClose() = assertEquals(ShizukuSettings.tcpPortId(5555, 7), ShizukuSettings.tcpPortId(5555, 7))

    @Test
    fun anotherPortIsLeftAlone() = assertNotEquals(ShizukuSettings.tcpPortId(5555, 7), ShizukuSettings.tcpPortId(5556, 7))

    @Test
    fun theSamePortAfterARebootIsLeftAlone() = assertNotEquals(ShizukuSettings.tcpPortId(5555, 7), ShizukuSettings.tcpPortId(5555, 8))
}
