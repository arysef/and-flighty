package dev.airframe

import java.time.Instant
import org.junit.Test
import org.junit.Assert.*

class TileTest {
    private val t=Instant.parse("2026-12-19T04:00:00Z").toEpochMilli()
    private val sample=Sample.library(CoreTest.shared,t)
    private val f=sample.visible.first{it.id=="coast" || it.code=="AA 16"}.copy(user="user",recordId="membership",
        ticket=Ticket("14A",booking="SAMPLEABC"))
    private val s=DisplayState(true,Settings(sample=false),Library(Snapshot(listOf(f),t,"user")),true,true)
    @Test fun privateDetailsAreSeparateAndStaleInformationIsMarked(){
        val next=widgetData(s,WidgetKind.NEXT,false,t)
        assertTrue(next.description.contains("AA 16"))
        assertTrue(next.primary.startsWith("Gate "))
        assertFalse(next.description.contains("SAMPLEABC"))
        assertFalse(next.description.contains("14A"))
        val opted=s.copy(settings=s.settings.copy(widgetTicket=true))
        assertFalse(widgetData(opted,WidgetKind.NEXT,false,t).description.contains("SAMPLEABC"))
        assertTrue(widgetData(opted,WidgetKind.PASS,true,t).description.contains("SAMPLEABC"))
        assertFalse(widgetData(opted,WidgetKind.MEMORY,false,t).description.contains("SAMPLEABC"))
        assertEquals("Offline",widgetData(s.copy(online=false),WidgetKind.NEXT,false,t).badge)
        assertEquals("Last known",widgetData(s,WidgetKind.NEXT,false,t+33*MINUTE).badge)
        assertTrue((next.progress?:-1f) in 0f..1f)
        val later=f.end+15*MINUTE
        val overdue=widgetData(s.copy(library=Library(s.library.cloud.copy(refreshedAt=later))),WidgetKind.NEXT,false,later)
        assertEquals("Check status",overdue.badge)
        assertNull(overdue.progress)
        assertFalse(widgetData(s.copy(ready=false),WidgetKind.NEXT,false,t).description.contains("AA"))
    }
    @Test fun separateHomeAndLockPreferencesDontExposeFriendTickets(){
        val friend=f.copy(user="guest",mine=false,sharedTraveler=true,owner="Test")
        val ui=s.copy(library=Library(s.library.cloud.copy(flights=listOf(friend))),
            settings=s.settings.copy(widgetHomeFriends=true,widgetTicket=true))
        assertEquals(friend.key,widgetData(ui,WidgetKind.NEXT,false,t).key)
        assertEquals(OPEN_HOME,widgetData(ui,WidgetKind.NEXT,true,t).key)
        val lock=ui.copy(settings=ui.settings.copy(widgetLockFriends=true))
        val other=widgetData(lock,WidgetKind.PASS,true,t)
        assertEquals(friend.key,other.key)
        assertFalse(other.description.contains("14A"))
        assertFalse(other.description.contains("SAMPLEABC"))
        assertNull(nextForWidget(listOf(friend.copy(archived=true)),t,true))
    }
    @Test fun memoryPointsToPassportAndReportsMyOwnHistory(){
        val info=widgetData(s.copy(library=sample,settings=Settings()),WidgetKind.MEMORY,false,t)
        assertEquals(OPEN_PASSPORT,info.key)
        assertTrue(info.primary.contains("flight"))
        assertTrue(info.from.isNotBlank())
        assertTrue(info.secondary.endsWith("mi"))
        assertTrue(widgetData(s.copy(library=sample,settings=Settings(kilometers=true)),WidgetKind.MEMORY,false,t)
            .secondary.endsWith("km"))
    }
}
