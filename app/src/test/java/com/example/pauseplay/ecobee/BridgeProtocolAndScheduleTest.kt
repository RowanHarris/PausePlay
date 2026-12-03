package com.example.pauseplay.ecobee

import com.example.pauseplay.ecobee.hap.HapHttpCodec
import com.example.pauseplay.ecobee.model.BridgeProtocol
import com.example.pauseplay.ecobee.model.EcobeeScheduleLogic
import com.example.pauseplay.ecobee.model.HomeKitPairingParser
import com.example.pauseplay.ecobee.model.IncomingBridgeMessage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.time.ZoneId
import java.time.ZonedDateTime

class BridgeProtocolAndScheduleTest {

    @Test
    fun pairingParser_parsesWrappedAioHomeKitJson() {
        val sampleKeyA = "a".repeat(64)
        val sampleKeyB = "b".repeat(64)
        val sampleKeyC = "c".repeat(64)
        val raw = """
            {
              "ecobee": {
                "AccessoryPairingID": "AA:BB:CC:DD:EE:FF",
                "AccessoryLTPK": "$sampleKeyA",
                "iOSPairingId": "12345678-1234-1234-1234-123456789abc",
                "iOSDeviceLTSK": "$sampleKeyB",
                "iOSDeviceLTPK": "$sampleKeyC",
                "AccessoryIP": "192.0.2.10",
                "AccessoryIPs": ["192.0.2.10"],
                "AccessoryPort": 51826,
                "Connection": "IP"
              }
            }
        """.trimIndent()

        val record = HomeKitPairingParser.parse(raw)
        assertEquals("ecobee", record.alias)
        assertEquals("AA:BB:CC:DD:EE:FF", record.accessoryPairingId)
        assertEquals(sampleKeyA, record.accessoryLtpkHex)
        assertEquals("192.0.2.10", record.accessoryIp)
        assertEquals(51826, record.accessoryPort)
    }

    @Test
    fun bridgeProtocol_parsesWorkerMessagesAndBuildsUrlsAndBackoff() {
        assertEquals(IncomingBridgeMessage.Pong, BridgeProtocol.parseIncoming("pong"))

        val welcome = BridgeProtocol.parseIncoming(
            """{"type":"welcome","bridge_id":"android-bridge","unit":"Thermostat","state":"idle","server_time":1234567890}""",
        ) as IncomingBridgeMessage.Welcome
        assertEquals("Thermostat", welcome.unit)
        assertEquals("idle", welcome.state)

        val cmd = BridgeProtocol.parseIncoming(
            """{"type":"command","id":"uuid-1","action":"fan_on","unit":"Thermostat","duration_sec":300,"replayed":true,"triggered_at":"2026-12-03T18:22:27.000Z"}""",
        ) as IncomingBridgeMessage.Command
        assertEquals("uuid-1", cmd.id)
        assertEquals("fan_on", cmd.action)
        assertEquals(300, cmd.durationSec)
        assertTrue(cmd.replayed)

        val ack = BridgeProtocol.buildAckJson("uuid-1", true, "homekit:fan_on")
        assertTrue(ack.contains("\"type\":\"ack\""))
        assertTrue(ack.contains("\"id\":\"uuid-1\""))
        assertTrue(ack.contains("\"ok\":true"))
        assertTrue(ack.contains("\"detail\":\"homekit:fan_on\""))

        assertEquals(
            "wss://example-bridge.workers.dev/v1/bridge/ws?bridge_id=android-bridge",
            BridgeProtocol.buildWebSocketUrl("https://example-bridge.workers.dev/", "android-bridge"),
        )
        assertEquals(
            "https://example-bridge.workers.dev/v1/health",
            BridgeProtocol.buildHealthUrl("wss://example-bridge.workers.dev/v1/bridge/ws"),
        )

        assertEquals(2_000L, BridgeProtocol.backoffDelayMs(0))
        assertEquals(4_000L, BridgeProtocol.backoffDelayMs(1))
        assertEquals(8_000L, BridgeProtocol.backoffDelayMs(2))
        assertEquals(16_000L, BridgeProtocol.backoffDelayMs(3))
        assertEquals(30_000L, BridgeProtocol.backoffDelayMs(4))
        assertEquals(30_000L, BridgeProtocol.backoffDelayMs(10))
    }

    @Test
    fun scheduleLogic_handlesMorningAndMidnightCrossingWindows() {
        val start = 4 * 60      // 04:00
        val end = 6 * 60 + 30   // 06:30

        assertFalse(EcobeeScheduleLogic.isWithinWindow(3 * 60 + 59, start, end))
        assertTrue(EcobeeScheduleLogic.isWithinWindow(4 * 60, start, end))
        assertTrue(EcobeeScheduleLogic.isWithinWindow(5 * 60, start, end))
        assertFalse(EcobeeScheduleLogic.isWithinWindow(6 * 60 + 30, start, end))

        // Midnight crossing: 23:30 -> 06:30
        val lateStart = 23 * 60 + 30
        val earlyEnd = 6 * 60 + 30
        assertFalse(EcobeeScheduleLogic.isWithinWindow(23 * 60 + 29, lateStart, earlyEnd))
        assertTrue(EcobeeScheduleLogic.isWithinWindow(23 * 60 + 30, lateStart, earlyEnd))
        assertTrue(EcobeeScheduleLogic.isWithinWindow(0 * 60 + 15, lateStart, earlyEnd))
        assertFalse(EcobeeScheduleLogic.isWithinWindow(6 * 60 + 30, lateStart, earlyEnd))

        // Next transition from 03:00 -> 04:00 same day
        val zone = ZoneId.of("America/New_York")
        val now = ZonedDateTime.of(2026, 12, 3, 3, 0, 0, 0, zone)
        val expected = ZonedDateTime.of(2026, 12, 3, 4, 0, 0, 0, zone).toInstant().toEpochMilli()
        assertEquals(expected, EcobeeScheduleLogic.nextTransitionEpochMillis(now, start, end))

        // Equal start and stop acts as always-active (24/7)
        assertTrue(EcobeeScheduleLogic.isWithinWindow(12 * 60, start, start))

        // 12-hour and 24-hour display formatting
        assertEquals("4:00 AM", EcobeeScheduleLogic.formatDisplayTime(4 * 60, is24Hour = false))
        assertEquals("04:00", EcobeeScheduleLogic.formatDisplayTime(4 * 60, is24Hour = true))
        assertEquals("12:00 AM", EcobeeScheduleLogic.formatDisplayTime(0, is24Hour = false))
        assertEquals("12:30 PM", EcobeeScheduleLogic.formatDisplayTime(12 * 60 + 30, is24Hour = false))
        assertEquals("11:45 PM", EcobeeScheduleLogic.formatDisplayTime(23 * 60 + 45, is24Hour = false))

        // Daily scheduled fan triggers (default 5:35 AM -> 6:00 AM)
        val fanOn = 5 * 60 + 35
        val fanOff = 6 * 60
        val beforeOn = ZonedDateTime.of(2026, 12, 3, 5, 30, 0, 0, zone)
        assertEquals(
            ZonedDateTime.of(2026, 12, 3, 5, 35, 0, 0, zone).toInstant().toEpochMilli(),
            EcobeeScheduleLogic.nextTriggerEpochMillis(beforeOn, fanOn),
        )
        // Rescheduling right as 5:35 AM fires with 60s safety lead must roll to tomorrow 5:35 AM
        val rightBeforeOn = ZonedDateTime.of(2026, 12, 3, 5, 34, 59, 0, zone)
        assertEquals(
            ZonedDateTime.of(2026, 12, 4, 5, 35, 0, 0, zone).toInstant().toEpochMilli(),
            EcobeeScheduleLogic.nextTriggerEpochMillis(rightBeforeOn, fanOn, minLeadSeconds = 60L),
        )
        assertEquals(
            ZonedDateTime.of(2026, 12, 3, 6, 0, 0, 0, zone).toInstant().toEpochMilli(),
            EcobeeScheduleLogic.nextTriggerEpochMillis(rightBeforeOn, fanOff, minLeadSeconds = 1L),
        )
    }

    @Test
    fun httpCodec_parsesChunkedAnd204Responses() {
        val noContent = "HTTP/1.1 204 No Content\r\n\r\n".toByteArray(Charsets.ISO_8859_1)
        val resp204 = HapHttpCodec.readPlainResponse(ByteArrayInputStream(noContent))
        assertEquals(204, resp204.statusCode)
        assertEquals(0, resp204.body.size)

        val chunked = (
            "HTTP/1.1 200 OK\r\n" +
                "Transfer-Encoding: chunked\r\n\r\n" +
                "5\r\nhello\r\n" +
                "6\r\n world\r\n" +
                "0\r\n\r\n"
            ).toByteArray(Charsets.ISO_8859_1)
        val respChunked = HapHttpCodec.readPlainResponse(ByteArrayInputStream(chunked))
        assertEquals(200, respChunked.statusCode)
        assertEquals("hello world", respChunked.body.toString(Charsets.UTF_8))
    }
}
