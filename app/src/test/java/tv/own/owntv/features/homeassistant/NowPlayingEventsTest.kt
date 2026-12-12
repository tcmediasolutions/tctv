package tv.own.owntv.features.homeassistant

import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NowPlayingEventsTest {
    private val fox = NowPlaying(
        channel = "FOX 5", channelNumber = "105", tvgId = "wxyz.us",
        logo = "https://example.com/wxyz.png",
        program = "College Football - Team A at Team B (Live)", category = "Sports",
        startMs = 1_794_000_000_000, endMs = 1_794_012_600_000, description = "Conference \"showdown\"\nline two",
    )

    @Test fun firstReportIsChannelChanged() =
        assertEquals("channel_changed", NowPlayingEvents.eventFor(null, fox))

    @Test fun sameStateSendsNothing() = assertNull(NowPlayingEvents.eventFor(fox, fox.copy()))

    @Test fun newProgrammeOnSameChannelIsProgramChanged() =
        assertEquals("program_changed", NowPlayingEvents.eventFor(fox, fox.copy(program = "News", startMs = 1_794_012_600_000)))

    @Test fun otherChannelIsChannelChanged() =
        assertEquals("channel_changed", NowPlayingEvents.eventFor(fox, fox.copy(channel = "ESPN", channelNumber = "7001", tvgId = "espn.us")))

    @Test fun stoppedOnlyAfterPlaying() {
        assertEquals("stopped", NowPlayingEvents.eventFor(fox, null))
        assertNull(NowPlayingEvents.eventFor(null, null))
    }

    @Test fun jsonHasAllFieldsWithOffsetTimesAndEscaping() {
        val j = NowPlayingEvents.json("channel_changed", fox, ZoneId.of("-07:00"))
        assertTrue(j, j.contains("\"event\":\"channel_changed\""))
        assertTrue(j, j.contains("\"tvg_id\":\"wxyz.us\""))
        assertTrue(j, j.contains("\"channel_number\":\"105\""))
        assertTrue(j, j.contains("-07:00\""))
        assertTrue(j, j.contains("\\\"showdown\\\"\\nline two"))
    }

    @Test fun stoppedJsonIsJustTheEvent() =
        assertEquals("{\"event\":\"stopped\"}", NowPlayingEvents.json("stopped", null))

    @Test fun missingFieldsAreOmitted() {
        val j = NowPlayingEvents.json("channel_changed", NowPlaying(channel = "X"))
        assertEquals("{\"event\":\"channel_changed\",\"channel\":\"X\"}", j)
    }
}
