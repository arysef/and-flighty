package dev.airframe

import java.io.File
import kotlin.math.abs
import org.junit.Assert.*
import org.junit.Test

class ChangeTest {
    private val now = 1_798_000_000_000L
    private val index = CoreTest.shared
    private val sample = Sample.library(index, now)
    private val f = sample.visible.first { it.mine && it.start > now }
    private val prefs = Settings(sample = false, alerts = true, noticePlan = true)

    private fun diff(x: Flight, y: Flight, p: Settings = prefs) =
        alertsBetween(listOf(x), listOf(y), p, now)

    @Test
    fun changesAreIdempotentAndRespectOwnership() {
        val other =
            f.copy(
                dep = f.dep.copy(gate = "Z12"),
                belt = "B9",
                equipment = f.equipment.copy(tail = "UPDATED"),
            )
        val alerts = diff(f, other)
        assertEquals(3, alerts.size)
        assertTrue(alerts.any { it.body.contains("Z12") })
        assertEquals(1, diff(f, other, prefs.copy(noticeGate = false)).size)
        assertEquals(2, diff(f, other, prefs.copy(noticeAircraft = false)).size)
        assertTrue(diff(other, other).isEmpty())
        assertTrue(diff(f, other.copy(archived = true)).isEmpty())
        assertTrue(diff(f, other.copy(mine = false)).isEmpty())
        assertTrue(diff(f, other, prefs.copy(sample = true)).isEmpty())
        assertTrue(diff(f, other, prefs.copy(alerts = false)).isEmpty())
        assertTrue(alertsBetween(emptyList(), listOf(f), prefs, now).isEmpty())
        assertTrue(diff(f, other.copy(user = "other")).isEmpty())
        assertEquals(3, diff(f, other.copy(mine = false), prefs.copy(friendAlerts = true)).size)
    }

    @Test fun separateFriendsAndPersonalChoicesApplyToLocalUpdates(){
        val friendsOnly=prefs.enableAlerts(false,false).enableAlerts(true,true)
        assertFalse(friendsOnly.personalAlerts)
        assertTrue(friendsOnly.alerts)
        val changed=f.copy(dep=f.dep.copy(gate="F1"))
        assertTrue(diff(f,changed,friendsOnly).isEmpty())
        assertEquals(1,diff(f,changed.copy(mine=false),friendsOnly).size)
        val custom=friendsOnly.changeAlerts(true){it.copy(noticeGate=false)}
        assertTrue(diff(f,changed.copy(mine=false),custom).isEmpty())
        assertTrue(custom.noticeGate)
        assertFalse(custom.enableAlerts(true,false).alerts)
        assertEquals(1,diff(f,changed,custom.enableAlerts(false,true)).size)
    }

    @Test fun friendRulesAndNewSharesAvoidDuplicateOrBackfilledAlerts(){
        val options=prefs.enableAlerts(true,true)
        val row=f.copy(user="friend",mine=false,sharedTraveler=true)
        val updated=row.copy(dep=row.dep.copy(gate="F5"))
        val person=TravelFriend("friend","Alex","Alex Test",true,false,alerts=FriendAlerts(1,true))
        fun diff(first:Flight,second:Flight,friend:TravelFriend=person)=
            alertsBetween(listOf(first),listOf(second),options,now,listOf(friend))
        assertTrue(diff(row,updated).isEmpty())
        assertTrue(diff(row,updated,person.copy(alerts=FriendAlerts(0,false))).isEmpty())
        assertTrue(diff(row,updated,person.copy(incomingHidden=true,alerts=FriendAlerts(3,false))).isEmpty())
        val landing=row.copy(arr=row.arr.copy(runway=Times(actual=now-1)))
        assertEquals("landed",diff(row,landing).single().category)
        assertTrue(diff(landing,landing.copy(arr=landing.arr.copy(gateTime=Times(actual=now)))).isEmpty())
        val before=Library(Snapshot(emptyList(),now-HOUR,"owner",friends=listOf(person)))
        val recent=row.copy(addedAt=now-5*MINUTE)
        val after=Library(before.cloud.copy(flights=listOf(recent,recent.copy(id="b"),recent.copy(id="c",addedAt=now-DAY))))
        assertTrue(after.changesAfter(before,options,now).single().title.contains("2 new flights"))
        assertTrue(after.changesAfter(after,options,now).isEmpty())
        assertTrue(after.changesAfter(Library(),options,now).isEmpty())
    }

    @Test fun crewReasonSilencesPassengerNoticesButKeepsOperationalChanges() {
        val next=f.copy(belt="B15",dep=f.dep.copy(gate="ZZ32"),
            updates=f.updates+Update(now-MINUTE,"plan","Filed"))
        fun kinds(ticket:Ticket)=diff(f,next.copy(ticket=ticket)).map{it.category}.toSet()
        val gate="gate-"+f.from.code
        assertEquals(setOf(gate,"plan","belt"),kinds(Ticket(cabin="Crew")))
        assertEquals(setOf(gate),kinds(Ticket(reason=2,cabin="Business")))
        assertTrue(kinds(Ticket()).contains("belt"))
    }

    @Test
    fun cancelledAndReinstatedAreNeverDoubled() {
        val cancelled =
            f.copy(cancelled = true, dep = f.dep.copy(gate = ""), equipment = Equipment())
        assertTrue(diff(f, cancelled).single().title.contains("cancelled"))
        assertTrue(diff(cancelled, f).single().title.contains("reinstated"))
        assertTrue(diff(cancelled, cancelled).isEmpty())
        assertTrue(diff(f, f.copy(divertedTo = index["BOS"])).single().title.contains("BOS"))
    }

    @Test
    fun distinguishForecastFromOfficialTime() {
        val future = f.copy(dep = f.dep.copy(gateTime = Times(f.start, f.start)))
        val prediction =
            future.copy(
                dep =
                    future.dep.copy(
                        gateTime = Times(f.start, f.start, prediction = f.start + 22 * MINUTE)
                    )
            )
        val forecast = diff(future, prediction).single()
        assertTrue(forecast.title.contains("prediction"))
        assertTrue(diff(future, prediction, prefs.copy(noticePredictions = false)).isEmpty())
        val revised =
            prediction.copy(
                dep =
                    prediction.dep.copy(
                        gateTime =
                            Times(
                                f.start,
                                f.start + 22 * MINUTE,
                                prediction = f.start + 22 * MINUTE,
                            )
                    )
            )
        assertEquals("depart", diff(prediction, revised).single().category)
        assertEquals(22, revised.dep.gateTime.delta)
    }

    @Test
    fun newInboundAndPlanEventsOnlyFireOnce() {
        val next =
            f.copy(
                updates =
                    f.updates +
                        listOf(
                            Update(now - MINUTE, "inbound", "Inbound arrived"),
                            Update(now - 2 * MINUTE, "plan", "Flight plan filed"),
                        )
            )
        assertEquals(setOf("inbound", "plan"), diff(f, next).map { it.category }.toSet())
        assertTrue(diff(next, next).isEmpty())
        assertTrue(diff(f, next, prefs.copy(noticePlan = false, noticeInbound = false)).isEmpty())
        val stale = f.copy(updates = f.updates + Update(now - DAY, "plan", "Flight plan filed"))
        assertTrue(diff(f, stale).isEmpty())
    }

    @Test
    fun reconnectDoesNotCountImportedTripTwice() {
        val local = manualFlight(f.code, f.from, f.to, f.originalStart, f.originalEnd)
        val synced =
            Library(local = listOf(local)).merge(Snapshot(flights = listOf(f), accountId = f.user))
        assertEquals(listOf(f), synced.visible)
        assertEquals(listOf(local), synced.clearAccount().visible)
        val distinct =
            synced.merge(Snapshot(flights = listOf(f.copy(mine = false)), accountId = f.user))
        assertEquals(2, distinct.visible.size)
    }

    @Test
    fun mapGeometryAndDateline() {
        val m = Earth.read(File("src/main/assets/earth.bin").inputStream(),
            File("src/main/assets/places.tsv").inputStream())
        assertTrue(m.places.size>=1200)
        assertTrue(m.places.all{abs(it.v.length-1)<.00001 && it.name.isNotBlank()})
        assertTrue(m.places.any{it.name=="Mexico City" && it.population>1_000_000})
        assertEquals(setOf(0, 1, 2, 3), m.paths.map { it.layer }.toSet())
        assertTrue(
            m.paths.all { shape ->
                shape.xy.asList().chunked(2).all { abs(it[0]) <= 180f && abs(it[1]) <= 90f }
            }
        )
        val a = Point(37.0, 179.0)
        val b = Point(37.0, -179.0)
        assertEquals(a, greatCircle(a, b, 0.0))
        assertEquals(b, greatCircle(a, b, 1.0))
        assertEquals(180.0, abs(greatCircle(a, b, 0.5).lon), 0.001)
        assertTrue(greatCircle(a, b, 0.5).lat > 37.0)
        assertTrue(greatCircle(Point(0.0, 0.0), Point(0.0, 180.0), 0.5).lon.isFinite())
    }
}
