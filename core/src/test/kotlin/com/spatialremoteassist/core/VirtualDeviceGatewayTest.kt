package com.spatialremoteassist.core

import com.spatialremoteassist.core.model.OperatingState
import com.spatialremoteassist.core.model.RobotError
import com.spatialremoteassist.core.model.RobotPart
import com.spatialremoteassist.core.smartthings.HttpRequest
import com.spatialremoteassist.core.smartthings.RobotCommand
import com.spatialremoteassist.core.smartthings.SmartThingsRobotGateway
import com.spatialremoteassist.core.virtual.VirtualFault
import com.spatialremoteassist.core.virtual.VirtualRobotVacuum
import com.spatialremoteassist.core.virtual.VirtualSmartThingsBackend
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class VirtualDeviceGatewayTest {
    private var now = 1_800_000_000_000L
    private val clock = { now }

    private fun setup(fault: VirtualFault = VirtualFault.BRUSH_TANGLE, faultAtStart: Boolean = true): Triple<VirtualRobotVacuum, VirtualSmartThingsBackend, SmartThingsRobotGateway> {
        val robot = VirtualRobotVacuum(fault, faultAtStart, clock = clock)
        val backend = VirtualSmartThingsBackend(robot, latencyMs = 0L..0L, clock = clock)
        return Triple(robot, backend, SmartThingsRobotGateway(backend, backend.deviceId, clock))
    }

    @Test
    fun `status endpoint uses SmartThings component-capability-attribute shape`() = runTest {
        val (_, backend, _) = setup()
        val response = backend.execute(HttpRequest("GET", "/v1/devices/${backend.deviceId}/status"))
        assertEquals(200, response.code)
        val battery = Json.parseToJsonElement(response.body).jsonObject["components"]!!.jsonObject["main"]!!
            .jsonObject["battery"]!!.jsonObject["battery"]!!.jsonObject
        assertNotNull(battery["value"])
        assertNotNull(battery["timestamp"])
    }

    @Test
    fun `unknown device returns 404 like the real API`() = runTest {
        val (_, backend, _) = setup()
        assertEquals(404, backend.execute(HttpRequest("GET", "/v1/devices/nope/status")).code)
    }

    @Test
    fun `gateway parses the jammed brush the virtual robot reports`() = runTest {
        val (_, _, gateway) = setup()
        val s = gateway.fetchSnapshot()
        assertEquals("POWERbot", s.label)
        assertEquals("Living room", s.room)
        assertEquals(RobotError.BRUSH_JAMMED, s.error)
        assertEquals(OperatingState.ERROR, s.state)
        assertTrue(s.brushCurrentRatio > 2f, "brush ratio ${s.brushCurrentRatio}")
        assertEquals(9, s.wearOf(RobotPart.MAIN_BRUSH))
        assertTrue(s.stuckEvents.size >= 9)
        assertTrue(s.firmwareUpdateAvailable)
    }

    @Test
    fun `robot refuses to start cleaning while jammed`() = runTest {
        val (_, _, gateway) = setup()
        assertFalse(gateway.send(RobotCommand.StartCleaning).accepted)
    }

    @Test
    fun `fault develops while cleaning and raises the error code`() = runTest {
        val (robot, _, gateway) = setup(VirtualFault.BRUSH_TANGLE, faultAtStart = false)
        assertEquals(RobotError.NONE, gateway.fetchSnapshot().error)
        assertTrue(gateway.send(RobotCommand.StartCleaning).accepted)
        repeat(50) { robot.tick(0.5f) }
        val s = gateway.fetchSnapshot()
        assertEquals(RobotError.BRUSH_JAMMED, s.error)
        assertTrue(s.path.size > 10)
    }

    @Test
    fun `self test fails before service and passes after`() = runTest {
        val (robot, _, gateway) = setup()
        assertTrue(gateway.send(RobotCommand.RunSelfTest(RobotPart.MAIN_BRUSH)).accepted)
        assertEquals(OperatingState.SELF_TEST, gateway.fetchSnapshot().state)
        now += 4000; robot.tick(4f)
        val failed = gateway.fetchSnapshot()
        assertFalse(failed.selfTest!!.passed)
        assertEquals(RobotError.BRUSH_JAMMED, failed.error)

        robot.servicePart(RobotPart.MAIN_BRUSH)
        gateway.send(RobotCommand.RunSelfTest(RobotPart.MAIN_BRUSH))
        now += 4000; robot.tick(4f)
        val passed = gateway.fetchSnapshot()
        assertTrue(passed.selfTest!!.passed)
        assertEquals(RobotError.NONE, passed.error)
        assertEquals(OperatingState.IDLE, passed.state)
        assertTrue(gateway.send(RobotCommand.StartCleaning).accepted)
    }

    @Test
    fun `firmware update takes time then clears the flag`() = runTest {
        val (robot, _, gateway) = setup(VirtualFault.NONE, faultAtStart = false)
        assertTrue(gateway.send(RobotCommand.InstallFirmware).accepted)
        assertEquals(OperatingState.UPDATING, gateway.fetchSnapshot().state)
        robot.tick(7f)
        val s = gateway.fetchSnapshot()
        assertFalse(s.firmwareUpdateAvailable)
        assertEquals("2026.11.1", s.firmwareVersion)
    }

    @Test
    fun `battery drains while cleaning and charges on the dock`() = runTest {
        val (robot, _, gateway) = setup(VirtualFault.NONE, faultAtStart = false)
        val start = gateway.fetchSnapshot().batteryPercent
        gateway.send(RobotCommand.StartCleaning)
        repeat(100) { robot.tick(1f) }
        val afterCleaning = gateway.fetchSnapshot().batteryPercent
        assertTrue(afterCleaning < start)
        gateway.send(RobotCommand.ReturnToDock)
        repeat(200) { robot.tick(1f) }
        val s = gateway.fetchSnapshot()
        assertEquals(OperatingState.CHARGING, s.state)
        assertTrue(s.batteryPercent > afterCleaning)
    }

    @Test
    fun `command body matches SmartThings commands format`() {
        val body = SmartThingsRobotGateway.commandJson(RobotCommand.ReturnToDock).toString()
        assertEquals(
            """{"component":"main","capability":"robotCleanerMovement","command":"setRobotCleanerMovement","arguments":["homing"]}""",
            body,
        )
    }
}
