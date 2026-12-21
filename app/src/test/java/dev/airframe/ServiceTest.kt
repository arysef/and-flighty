package dev.airframe

import com.google.protobuf.Timestamp
import dev.airframe.wire.Wire.*
import java.time.LocalDate
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import okio.ByteString
import org.junit.*
import org.junit.Assert.*

class ServiceTest {
    private lateinit var service: FlightService
    private lateinit var server: MockWebServer
    private val index = CoreTest.shared
    private val who = "owner"
    private val session = "synthetic-opaque-value"
    private val now = 1_800_000_000_000L

    private fun at(seconds: Long) = Timestamp.newBuilder().setSeconds(now / 1000 + seconds).build()

    private val airline =
        RemoteAirline.newBuilder()
            .setId("carrier")
            .setIata("AA")
            .setName("American Airlines")
            .build()

    private fun airport(code: String) =
        RemoteAirport.newBuilder().setId("id-$code").setIata(code).build()

    private fun flight(id: String = "day-one") =
        RemoteFlight.newBuilder()
            .setId(id)
            .setFlightNumber("100")
            .setAirlineId("carrier")
            .setEquipment(
                RemoteFlightEquipment.newBuilder()
                    .setTailNumber("N_TEST")
                    .setModelName("Test plane")
            )
            .setDeparture(
                RemoteFlightDeparture.newBuilder()
                    .setAirportId("id-JFK")
                    .setGate("42")
                    .setSchedule(
                        RemoteFlightSchedule.newBuilder()
                            .setGateOriginal(at(-600))
                            .setGateActual(at(-480))
                            .setRunwayEstimated(at(360))
                    )
            )
            .setArrival(
                RemoteFlightArrival.newBuilder()
                    .setScheduledAirportId("id-LHR")
                    .setPredicted(
                        RemoteFlightGatePrediction.newBuilder().setGate("A7").setIsUnlocked(false)
                    )
                    .setSchedule(
                        RemoteFlightSchedule.newBuilder()
                            .setGateOriginal(at(30000))
                            .setGateEstimated(at(30600))
                    )
            )
            .setTurnaroundPrediction(
                RemoteFlightTurnaroundPrediction.newBuilder()
                    .setGateArrival(at(30400))
                    .setPublished(true)
            )
            .addChanges(
                RemoteFlightChange.newBuilder()
                    .setEventTime(at(-500))
                    .setGateEventsPayload(
                        RemoteFlightChangeGateEventsPayload.newBuilder()
                            .setGate("42")
                            .setTerminal("8")
                    )
            )
            .addChanges(
                RemoteFlightChange.newBuilder()
                    .setEventTime(at(-100))
                    .setTailNumberChangedEventPayload(
                        RemoteFlightChangeTailNumberChangedEventPayload.newBuilder()
                            .setTailNumber("N_TEST")
                    )
            )
            .build()

    @Test fun aircraftStopsFollowTheLinkedFlightsOnTheWireRegardlessOfUpdateCount(){
        fun leg(id:String,from:String,to:String,depart:Long,arrive:Long)=flight(id).toBuilder()
            .clearTurnaroundPrediction()
            .setDeparture(RemoteFlightDeparture.newBuilder().setAirport(airport(from))
                .setSchedule(RemoteFlightSchedule.newBuilder().setGateOriginal(at(depart))))
            .setArrival(RemoteFlightArrival.newBuilder().setScheduledAirport(airport(to))
                .setSchedule(RemoteFlightSchedule.newBuilder().setGateOriginal(at(arrive))))
            .build()
        val first=leg("first","PHL","BOS",-2500,300)
        val last=leg("last","BOS","JFK",4600,8200)
        val outbound=leg("own","JFK","LHR",12300,38400)
        val mapper=FlightMapping(index)
        for(order in listOf(listOf(first,last),listOf(last,first))){
            val raw=outbound.toBuilder().clearChanges().addAllInbounds(order).build()
            val mapped=checkNotNull(mapper.flight(RemoteFlight.parseFrom(raw.toByteArray())))
            assertTrue(mapped.updates.isEmpty())
            assertEquals("last",mapped.incomingAtOrigin()?.id)
            assertEquals(2,mapped.inboundStopsAway(now))
        }
        val landed=first.toBuilder().setArrival(first.arrival.toBuilder()
            .setSchedule(first.arrival.schedule.toBuilder().setRunwayActual(at(-60)))).build()
        val refreshed=checkNotNull(mapper.flight(outbound.toBuilder().addInbounds(landed).addInbounds(last).build()))
        assertEquals(2,refreshed.updates.size)
        assertEquals(1,refreshed.inboundStopsAway(now))
        // A missing gate ETA must not move the aircraft's final delivery
        // leg behind a previous flight that has a gate schedule.
        val runwayOnly=last.toBuilder().setArrival(last.arrival.toBuilder()
            .setSchedule(RemoteFlightSchedule.newBuilder().setRunwayEstimated(at(7600)))).build()
        val partial=checkNotNull(mapper.flight(outbound.toBuilder().addInbounds(first).addInbounds(runwayOnly).build()))
        assertEquals("last",partial.incomingAtOrigin()?.id)
        assertEquals(2,partial.inboundStopsAway(now))
    }

    @Test fun partialAirportAndBoardingMessagesDoNotInventCoordinatesOrAnOpenGate(){
        val mapper=FlightMapping(index)
        fun point(location:RemoteLocation.Builder)=mapper.port(
            airport("JFK").toBuilder().setLocation(location).build(),"id-JFK")?.pos
        val jfk=checkNotNull(index["JFK"]?.pos)
        assertEquals(jfk,point(RemoteLocation.newBuilder()))
        assertEquals(jfk,point(RemoteLocation.newBuilder().setLatitude(40.64)))
        assertEquals(jfk,point(RemoteLocation.newBuilder().setLongitude(-73.78)))
        assertEquals(jfk,point(RemoteLocation.newBuilder().setLatitude(0.0).setLongitude(0.0)))
        assertEquals(Point(40.64,-73.78),point(RemoteLocation.newBuilder().setLatitude(40.64).setLongitude(-73.78)))
        val src=flight()
        val status=RemoteFlightDepartureBoardingInfo.newBuilder().setLastUpdated(at(-30))
        fun mapped()=checkNotNull(mapper.flight(src.toBuilder()
            .setDeparture(src.departure.toBuilder().setAirport(airport("JFK")).setBoardingInfo(status))
            .setArrival(src.arrival.toBuilder().setScheduledAirport(airport("LHR"))).build()))
        assertEquals("",mapped().dep.boarding)
        status.setBoardingStatus(0)
        assertEquals("Gate open",mapped().dep.boarding)
        status.setBoardingStatus(2)
        assertEquals("Last call",mapped().dep.boarding)
    }

    private fun member(
        id: String = who,
        day: String = "day-one",
        tombstone: Boolean = false,
    ): SyncResponseData {
        val m =
            RemoteUserFlight.newBuilder()
                .setUserId(id)
                .setId("$id-$day")
                .setFlight(flight(day))
                .setUpdated(at(-440))
                .setIsMine(true)
        if (tombstone) m.deleted = at(-20)
        return SyncResponseData.newBuilder().setRemoteUserFlight(m).build()
    }

    private fun refs() =
        SyncResponseProto.newBuilder()
            .addData(
                SyncResponseData.newBuilder().setRemoteUser(RemoteUser.newBuilder().setId(who))
            )
            .addData(SyncResponseData.newBuilder().setRemoteAirport(airport("JFK")))
            .addData(SyncResponseData.newBuilder().setRemoteAirport(airport("LHR")))
            .addData(SyncResponseData.newBuilder().setRemoteAirline(airline))
            .addData(
                SyncResponseData.newBuilder()
                    .setRemoteTicket(
                        RemoteTicket.newBuilder()
                            .setUserId(who)
                            .setFlightId("day-one")
                            .setSeatNumber("18C")
                    )
            )
            .addData(
                SyncResponseData.newBuilder()
                    .setRemoteUserFlightNote(
                        RemoteUserFlightNote.newBuilder()
                            .setFlightId("day-one")
                            .setNote("Private note")
                    )
            )

    private fun page(next: String) =
        refs()
            .setPagination(
                SyncResponseProtoSyncPagination.newBuilder().setMoreData(true).setNextUrl(next)
            )
            .build()

    private fun bytes(msg: com.google.protobuf.MessageLite) =
        MockResponse().setBody(Buffer().write(msg.toByteArray()))

    private fun respond(msg: com.google.protobuf.MessageLite) = server.enqueue(bytes(msg))

    @Before
    fun setup() {
        server = MockWebServer()
        server.start()
        service =
            FlightService(
                index,
                server.url("/"),
                server.url("/ws").toString().replaceFirst("http", "ws"),
            ) {
                now
            }
    }

    @After
    fun end() {
        server.shutdown()
    }

    @Test
    fun failedIpv6ConnectionFallsBackToIpv4BeforeSendingTheRequest() {
        // The Samsung's active VPN provided AAAA records and had no IPv6 route.
        val v4 = java.net.InetAddress.getByName("127.0.0.1")
        val v6 = java.net.InetAddress.getByName("::1")
        val dns = object : okhttp3.Dns {
            override fun lookup(hostname: String) = listOf(v6, v4)
        }
        MockWebServer().use { local ->
            local.start(v4, 0)
            local.enqueue(bytes(refs().addData(member()).build()))
            val origin = local.url("/").newBuilder().host("localhost").build()
            val fallback = FlightService(index, origin, dns = dns) { now }
            assertEquals(who, fallback.sync(session).accountId)
            assertEquals(1, local.requestCount)
            assertEquals(0L, local.takeRequest().bodySize)
        }
    }

    @Test
    fun activeAccessRequiresARealCurrentPlan() {
        fun plan(status: Int, expires: Long, deleted: Boolean = false): SyncResponseData {
            val row = RemoteSubscription.newBuilder().setId("test-plan")
                .setProductId("synthetic").setStatus(status)
                .setUpdated(at(-500)).setExpirationDate(at(expires))
            if (deleted) row.deleted = at(-10)
            return SyncResponseData.newBuilder().setRemoteSubscription(row).build()
        }
        fun read(vararg plans: SyncResponseData): Snapshot {
            respond(refs().addData(member()).addAllData(plans.asList()).build())
            return service.sync(session)
        }
        val active = read(plan(0, 5000))
        assertTrue(active.activeAccess)
        assertEquals(now + 5000_000L, active.accessUntil)
        assertFalse(read().activeAccess)
        assertFalse(read(plan(0, -1)).activeAccess)
        assertFalse(read(plan(1, 100)).activeAccess)
        assertFalse(read(plan(2, 100)).activeAccess)
        assertFalse(read(plan(0, 5000), plan(0, 5000, true)).activeAccess)
        assertFalse(read(SyncResponseData.newBuilder()
            .setRemoteSubscription(RemoteSubscription.getDefaultInstance()).build()).activeAccess)
    }

    @Test
    fun twoPageSyncBodylessCredentialsAndPredictions() {
        respond(page("/v1/sync/full?after=10&v=2"))
        respond(
            SyncResponseProto.newBuilder()
                .addData(member())
                .addData(member(day = "day-two"))
                .build()
        )
        val s = service.sync(session)
        assertEquals(2, s.flights.size)
        val f = s.flights.first()
        assertEquals("AA 100", f.code)
        assertEquals("JFK", f.from.code)
        assertEquals("Europe/London", f.to.zoneName)
        assertEquals("18C", f.ticket.seat)
        assertEquals("Private note", f.ticket.note)
        assertEquals("42", f.dep.gate)
        assertEquals("", f.arr.predictedGate)
        assertEquals(now + 30_400_000, f.arr.gateTime.prediction)
        assertEquals(now + 30_600_000, f.arr.gateTime.estimate)
        assertEquals(Phase.TAXI_OUT, f.phase(now))
        assertEquals(listOf("tail", "gate"), f.updates.map { it.kind })
        assertEquals(2, server.requestCount)
        val a = server.takeRequest()
        val b = server.takeRequest()
        assertEquals("/v1/sync/full", a.path)
        assertEquals("/v1/sync/full?after=10&v=2", b.path)
        for (request in listOf(a, b)) {
            assertEquals("POST", request.method)
            assertEquals(0L, request.bodySize)
            assertEquals("Bearer $session", request.getHeader("Authorization"))
            assertEquals(now.toString(), request.getHeader("X-Flighty-Sent-At"))
            // A generic user agent can return a valid-looking sync without shared flights.
            val client = requireNotNull(request.getHeader("User-Agent"))
            assertTrue(client.startsWith("Flighty 4.12.4 (4909) dev.airframe.personal "))
            assertTrue(client.contains("Android"))
            val caps = requireNotNull(request.getHeader("X-Flighty-Client-Capabilities"))
            assertTrue(caps.matches(Regex("[A-Za-z0-9_-]+")))
            val features =
                ClientCapabilitiesProto.parseFrom(java.util.Base64.getUrlDecoder().decode(caps))
            assertEquals(listOf(1, 2, 3), features.featuresList)
        }
    }

    @Test fun airportRestrictionsRetainTheirScopeClockAndExpirationOffline(){
        val src=flight()
        val work=RemoteFlightNotam.newBuilder().setTitle("Taxiway work").setBody("Use the west apron")
            .setStart(at(4500)).setEnd(at(7500)).build()
        val source=src.toBuilder()
            .setFaaTmiInfo(RemoteFlightFaaTmiInfo.newBuilder().setFlightIsTargeted(true)
                .setReason("Low visibility").setStartTime(at(-60)).setEndTime(at(300)))
            .setEurocontrolRegulation(RemoteFlightEurocontrolRegulation.newBuilder()
                .setReason("Capacity").setStartTime(at(800)).setEndTime(at(1400)))
            .setDeparture(src.departure.toBuilder()
                .addNotams(work).addNotams(work)
                .addNotams(RemoteFlightNotam.newBuilder().setBody("Unspecified work").setEnd(at(120)))
                .setFaaTerminalConstraints(RemoteFlightFaaTerminalConstraint.newBuilder()
                    .addReasons("Departure rate").setExpirationTime(at(1200))))
            .setArrival(src.arrival.toBuilder()
                .setAerodromeClosed(RemoteFlightAerodromeClosed.newBuilder()
                    .setReason("Emergency exercises").setStartTime(at(3000)).setEndTime(at(4200)))
                .setFaaPlannedInitiative(RemoteFlightFaaPlannedInitiative.newBuilder()
                    .addTmiType(1).setProbability(1).setExpirationTime(at(-5)))
                .addNotams(work)
                .addNotams(RemoteFlightNotam.newBuilder().setTitle("Invalid dates")
                    .setStart(at(3600)).setEnd(at(3500))))
            .build()
        val map=FlightMapping.from(FlightMapping.snapshot(refs().build().dataList,who,index,now),index)
        val saved=checkNotNull(map.flight(source))
        val codec=kotlinx.serialization.json.Json
        val f=codec.decodeFromString(Flight.serializer(),codec.encodeToString(Flight.serializer(),saved))
        val active=f.currentNotices(now)
        assertEquals(active.toString(),7,active.size)
        assertTrue(active.none{it.title.contains("ground delay") || it.title=="Invalid dates"})
        assertEquals(2,active.count{it.title=="Taxiway work"})
        val closure=active.single{it.title=="Airport closure"}
        assertEquals("LHR · Airport closure",closure.heading())
        assertEquals(f.to,closure.port(f))
        assertTrue(closure.description(f,now,true).startsWith("Starts "+f.to.format(now+3000_000,"MMM d, HH:mm")))
        assertTrue(closure.description(f,now,true).replace('\u00a0',' ').contains(f.to.format(now+4200_000,"HH:mm z")))
        assertTrue(closure.description(f,now+3000_000,false).startsWith("Until "+f.to.format(now+4200_000,"MMM d, h:mm a z")))
        assertTrue(closure.description(f,now,false).endsWith("Emergency exercises"))
        assertTrue(closure in f.currentNotices(now+4200_000-1))
        assertFalse(closure in f.currentNotices(now+4200_000))
        assertEquals(3,f.currentNotices(now+1400_000).size)
        assertTrue(f.currentNotices(now+7500_000).isEmpty())
        assertTrue(f.copy(divertedTo=index["MUC"]).currentNotices(now).isEmpty())
        assertTrue(f.copy(cancelled=true).currentNotices(now).isEmpty())
        val old=f.copy(operations=emptyList(),notices=listOf("Terminal access\nEarlier information"),checkedAt=now-HOUR)
        assertTrue(old.currentNotices(now).single().description(old,now,true).startsWith("Saved report"))
        assertTrue(old.currentNotices(now+DAY).isEmpty())
    }

    @Test fun delayReasonsExpireWithTheCorrectAirportInsteadOfBecomingPermanentNotices(){
        val src=flight()
        val source=src.toBuilder()
            .setDeparture(src.departure.toBuilder().setAirportDelay(RemoteFlightAirportDelay.newBuilder()
                .setAverageDelayMinutes(19).setReason("Fog").setLastUpdated(at(-200)).setExpirationTime(at(-1))))
            .setArrival(src.arrival.toBuilder().setAirportDelay(RemoteFlightAirportDelay.newBuilder()
                .setAverageDelayMinutes(77).setReason("  Runway capacity  ").setLastUpdated(at(-30)).setExpirationTime(at(600))))
            .build()
        val mapping=FlightMapping.from(FlightMapping.snapshot(refs().build().dataList,who,index,now),index)
        val mapped=checkNotNull(mapping.flight(source))
        assertEquals("Fog",mapped.dep.reasonAt(now-MINUTE))
        assertNull(mapped.dep.reasonAt(now))
        assertNull(mapped.dep.delayAt(now))
        assertEquals("Runway capacity",mapped.arr.reasonAt(now))
        assertEquals(77,mapped.arr.delayAt(now))
        assertEquals(now-30_000,mapped.arr.delayUpdated)
        assertTrue(mapped.notices.none{it.contains("Runway capacity") || it.contains("Fog")})
        assertFalse(mapped.arr.conditionsForBrief(now,false)!!.delay!!.contains("Fog"))
        assertNull(mapped.arr.reasonAt(now+10*MINUTE))
        assertNull(mapped.arr.delayAt(now+10*MINUTE))
        assertNull(mapped.arr.conditionsForBrief(now+10*MINUTE,false)?.delay)
    }

    @Test fun directoryWorksWithoutAnExistingFlightAndNeverMixesPersonalDetails(){
        fun type(id:String,name:String,iata:String,icao:String,deleted:Boolean=false)=SyncResponseData.newBuilder()
            .setRemoteAircraftType(RemoteAircraftType.newBuilder().setId(id).setName(name).setIcao(icao)
                .setIata(iata).setManufacturer("Example").apply{if(deleted)setDeleted(at(-1))}).build()
        val first=type("one","A321-200","321","A321")
        val second=type("two","A321-231","321","A321")
        val old=type("old","A350","359","A359")
        val removed=type("old","A350","359","A359",true)
        val data=refs().addData(first).addData(second).addData(removed).addData(old)
            .addData(SyncResponseData.newBuilder().setRemoteInitialPersonalizationSettings(
                RemoteInitialPersonalizationSettings.newBuilder()
                    .addAirlineIds("carrier").addAirlineIds("carrier").addAirlineIds("deleted")
                    .addAirportIds("id-LHR").addAirportIds("id-JFK").addAirportIds("unknown"))).build()
        val s=FlightMapping.snapshot(data.dataList,who,index,now)
        assertEquals(listOf("AA"),s.suggestedAirlines)
        assertEquals(listOf("LHR","JFK"),s.suggestedAirports)
        assertTrue(s.flights.isEmpty())
        val list=AircraftDirectory(s)
        assertEquals(listOf("one","two"),list.search("a-321").map{it.modelId})
        assertEquals("two",list.matching("Example A321 231")?.modelId)
        assertNull(list.matching("A321"))
        assertNull(list.matching("321"))
        assertTrue(list.search("A350").isEmpty())
        val full=flight().toBuilder().setEquipment(RemoteFlightEquipment.newBuilder()
            .setModelId("one").setTailNumber("N101A")).build()
        val f=FlightMapping.from(s,index).flight(full)!!
        assertEquals("A321-200",f.equipment.model)
        assertEquals("N101A",f.equipment.tail)
        assertEquals("321",f.equipment.iata)
        val fallback=AircraftDirectory(s.copy(aircraft=emptyMap(),flights=listOf(f)))
        assertEquals("",fallback.matching("321")!!.tail)
    }

    @Test fun lookupUsesHistoricalDateAndRejectsMissingOrDeletedAircraft(){
        val day=LocalDate.parse("2011-11-22")
        val plane=RemoteAircraftType.newBuilder().setId("type").setName("Sample A321")
            .setIcao("A321").setManufacturer("Airbus")
        fun serve()=respond(AutocompleteAircraftTypeResponseProto.newBuilder().setAircraftType(plane).build())
        serve()
        val model=service.aircraft(session," g-Test ",day)!!
        assertEquals("type",model.modelId)
        assertEquals("Sample A321",model.model)
        assertEquals("A321",model.icao)
        assertEquals("",model.tail)
        val req=server.takeRequest()
        assertEquals("/v1/autocomplete/aircraftTypeFromTail",req.path)
        val request=AutocompleteAircraftTypeRequestProto.parseFrom(req.body.readByteArray())
        assertEquals("G-TEST",request.tailNumber)
        assertEquals("2011-11-22",request.departureDate)
        plane.setDeleted(at(-2))
        serve()
        assertNull(service.aircraft(session,"G-TEST",day))
        respond(AutocompleteAircraftTypeResponseProto.getDefaultInstance())
        assertNull(service.aircraft(session,"N123X",day))
        for(raw in listOf("T","12345","A-","B 777","AA-\n12")){
            assertNull(raw.validRegistration())
            assertTrue(runCatching{service.aircraft(session,raw,day)}.isFailure)
        }
        assertEquals(3,server.requestCount)
    }

    @Test fun missingPageIsCheckedBeforeReplacingHistory() {
        val full=refs().addData(member()).addData(member(day="day-two")).build()
        val previous=FlightMapping.snapshot(full.dataList,who,index,now)
        val first=refs().addData(member()).build()
        respond(first)
        respond(full)
        val saved=service.verifiedSync(session,who,previous)
        assertEquals(previous.flights,saved.flights)
        assertEquals(2,server.requestCount)
        respond(first)
        respond(first)
        val removedElsewhere=service.verifiedSync(session,who,previous)
        assertEquals("day-one",removedElsewhere.flights.single().id)
        assertEquals(4,server.requestCount)
        respond(first)
        val removal=FlightEdit(who,previous.flights.last(),ChangeKind.REMOVE)
        assertEquals(1,service.verifiedSync(session,who,previous,removal).flights.size)
        assertEquals(5,server.requestCount)
        repeat(5){assertEquals(0L,server.takeRequest().bodySize)}
    }

    @Test fun rejectIncompleteDirectoryAndConflictingMemberships() {
        val full=refs().addData(member()).addData(member(day="day-two")).build()
        val previous=FlightMapping.snapshot(full.dataList,who,index,now)
        val blank=SyncResponseProto.newBuilder().addData(full.dataList.first()).build()
        fun partial(){
            val e=assertThrows(AccessProblem::class.java){service.verifiedSync(session,who,previous)}
            assertEquals(AccessProblem.Reason.PARTIAL,e.reason)
        }
        respond(blank)
        respond(blank)
        partial()
        respond(refs().addData(member()).build())
        respond(refs().addData(member(day="day-two")).build())
        partial()
        val duplicate=SyncResponseData.newBuilder().setRemoteUserFlight(
            member().remoteUserFlight.toBuilder().setId("other-membership")).build()
        respond(full.toBuilder().addData(duplicate).build())
        partial()
        assertEquals(5,server.requestCount)
        val local=Library(cloud=previous)
        assertThrows(AccessProblem::class.java){local.merge(previous.copy(skipped=1))}
        assertEquals(2,local.cloud.flights.size)
    }

    @Test fun missingTicketGetsAReadOnlyRecheckBeforeAnEdit() {
        val full=refs().addData(member()).build()
        val earlier=FlightMapping.snapshot(full.dataList,who,index,now)
        val withoutTickets=SyncResponseProto.newBuilder().addAllData(full.dataList.filterNot{
            it.hasRemoteTicket() || it.hasRemoteUserFlightNote()
        }).build()
        respond(withoutTickets)
        respond(full)
        assertEquals("18C",service.verifiedSync(session,who,earlier).flights.single().ticket.seat)
        assertEquals(2,server.requestCount)
    }

    @Test
    fun laterDeletionWinsDespiteOrder() {
        respond(
            refs()
                .addData(member(tombstone = true))
                .addData(member())
                .addData(member(day = "new"))
                .build()
        )
        assertEquals(listOf("new"), service.sync(session).flights.map { it.id })
    }

    @Test
    fun explicitSharesOnlyAndTicketsDoNotLeak() {
        fun relation(id: String, hidden: Boolean) =
            SyncResponseData.newBuilder()
                .setRemoteConnectedFriendRelationship(
                    RemoteConnectedFriendRelationship.newBuilder()
                        .setReceiverUserId(who)
                        .setSenderUserId(id)
                        .setSenderFirstName("Jamie")
                        .setSenderHidingFlights(hidden)
                )
        respond(
            refs()
                .addData(relation("friend", false))
                .addData(relation("hidden", true))
                .addData(member())
                .addData(member("friend"))
                .addData(member("hidden"))
                .addData(member("unknown"))
                .build()
        )
        val s = service.sync(session)
        assertEquals(2, s.flights.size)
        assertEquals(2, s.flights.map { it.key }.distinct().size)
        val friend = s.flights.single { !it.mine }
        assertEquals("Jamie", friend.owner)
        assertEquals(Ticket(), friend.ticket)
    }

    private fun assertPreviewRead(row:Flight) {
        val state=DisplayState(connected=true,settings=Settings(sample=false))
        assertTrue(row.user.isEmpty() && row.recordId.isBlank())
        assertEquals(now,state.checked(row))
        assertNull(state.timingNote(row,now))
        assertTrue(state.timingNote(row,now+13*MINUTE)!!.contains("Last known"))
        assertTrue(state.copy(online=false).timingNote(row,now)!!.contains("Offline"))
        // Reopening an old preview after another trip sync cannot refresh it.
        val newer=state.copy(library=Library(cloud=Snapshot(refreshedAt=now+17*MINUTE)))
        assertTrue(newer.stale(row,now+17*MINUTE))
        assertTrue(newer.stale(row.copy(checkedAt=0),now+17*MINUTE))
    }

    @Test
    fun searchWithFlightNumberAndRouteUsesLocalDateAndServerIds() {
        respond(refs().addData(member()).build())
        val s = service.sync(session)
        server.takeRequest()
        val d = LocalDate.parse("2026-12-25")
        for (q in listOf(Lookup.Number("AA", "100"), Lookup.Route("JFK", "LHR"))) {
            respond(
                SearchResponseProto.newBuilder()
                    .setResponse(SearchResponseProtoResponse.newBuilder().addFlights(flight()))
                    .build()
            )
            val result=service.search(session,s,q,d).single()
            assertEquals("AA 100",result.code)
            assertPreviewRead(result)
            val call = server.takeRequest()
            assertEquals("/v1/search", call.path)
            assertNull(call.getHeader("X-Flighty-Sent-At"))
            val request = SearchRequestProto.parseFrom(call.body.readByteArray())
            assertEquals(d.toString(), request.departureDate)
            if (q is Lookup.Number) assertEquals("carrier", request.flightNumberSearch.airlineId)
            else assertEquals("id-LHR", request.routeSearchProto.destination.airport.id)
        }
    }

    @Test fun metroAreaSearchUsesCityIdsAndExcludesTombstones(){
        fun city(code:String,name:String,port:String,deleted:Boolean=false)=SyncResponseData.newBuilder()
            .setRemoteMetroArea(RemoteMetroArea.newBuilder().setIata(code).setName(name).addAirportId("id-$port")
                .apply{if(deleted)setDeleted(at(-3))})
        respond(refs().addData(city("NYC","New York City","JFK"))
            .addData(city("LON","London","LHR")).addData(city("OFF","Removed","JFK",true)).build())
        val account=service.sync(session)
        server.takeRequest()
        assertEquals(setOf("NYC","LON"),account.metros.keys)
        assertEquals(listOf("JFK"),account.metros["NYC"]?.airports)
        respond(SearchResponseProto.newBuilder().setResponse(SearchResponseProtoResponse.newBuilder().addFlights(flight())).build())
        service.search(session,account,Lookup.Route("NYC","LON",true,true),LocalDate.parse("2026-12-19"))
        val req=SearchRequestProto.parseFrom(server.takeRequest().body.readByteArray()).routeSearchProto
        assertFalse(req.origin.hasAirport())
        assertEquals("NYC",req.origin.metro.id)
        assertEquals("LON",req.destination.metro.id)
    }

    @Test
    fun airportBoardAndRefreshPreserveOwner() {
        respond(refs().addData(member()).build())
        val s = service.sync(session)
        server.takeRequest()
        val port = index["JFK"]!!
        respond(
            RemoteAirportCardResponseProto.newBuilder()
                .setAirport(airport("JFK"))
                .setSummary(
                    RemoteAirportCardResponseProtoSummary.newBuilder().setTitle("Minor delays")
                )
                .build()
        )
        assertEquals("Minor delays", service.airport(session, s, port).title)
        assertEquals("/v1/airport-status/id-JFK", server.takeRequest().path)
        respond(
            RemoteAirportBoardResponseProto.newBuilder()
                .setToday(RemoteAirportBoardResponseProtoDay.newBuilder().addFlights(flight()))
                .build()
        )
        val board=service.board(session,s,port,true)
        val preview=board.flights.single()
        assertEquals("JFK",preview.from.code)
        assertPreviewRead(preview)
        assertEquals(board.fetched,preview.checkedAt)
        assertEquals("/v1/airport-board/id-JFK/DEPARTURE", server.takeRequest().path)
        respond(
            GetSharingLinkResponseProto.newBuilder()
                .addAllFlights(member().remoteUserFlight)
                .build()
        )
        val f = service.detail(session, s, s.flights.single())
        assertEquals("18C", f.ticket.seat)
        assertEquals(who, f.user)
        assertEquals("/v1/flight/day-one", server.takeRequest().path)
    }

    @Test fun smallReadsKeepTicketsAndNeverAcceptAnOlderOrUnrelatedFlight(){
        respond(refs().addData(member()).build())
        val s=service.sync(session)
        server.takeRequest()
        val f=s.flights.single()
        fun page(vararg records:SyncResponseData)=respond(SyncResponseProto.newBuilder()
            .addAllData(records.toList()).build())
        fun row(raw:RemoteFlight)=SyncResponseData.newBuilder()
            .setRemoteUserFlight(member().remoteUserFlight.toBuilder().setFlight(raw)).build()
        val changed=flight().toBuilder().setDeparture(flight().departure.toBuilder().setGate("H2"))
            .setUpdated(at(-30)).build()
        page(row(changed),member(day="other"))
        val updated=service.poll(session,s,f)
        val request=server.takeRequest()
        assertEquals("/v1/sync/content/flight/day-one",request.path)
        assertEquals("POST",request.method)
        assertEquals(0L,request.bodySize)
        assertEquals(now,updated.checkedAt)
        assertEquals("H2",updated.dep.gate)
        assertEquals("18C",updated.ticket.seat)
        assertEquals(f.ticket,updated.ticket)
        assertEquals(f.recordId,updated.recordId)
        fun reject(record:Flight=updated,reason:AccessProblem.Reason=AccessProblem.Reason.PARTIAL) {
            val base=s.copy(flights=listOf(record))
            val result=runCatching{service.poll(session,base,record)}.exceptionOrNull()
            assertEquals(reason,(result as? AccessProblem)?.reason)
        }
        for(invalid in listOf(member("someone-else"),member(day="other"),member(tombstone=true),member(),
            row(changed.toBuilder().setUpdated(at(-120)).build()),
            row(changed.toBuilder().setArrival(changed.arrival.toBuilder().clearSchedule()).build()),
            row(changed.toBuilder().setFlightNumber("101").build()))){
            page(invalid)
            reject()
        }
        page(row(changed),row(changed))
        reject()
        respond(page("?page=2"))
        reject()
        val count=server.requestCount
        reject(f.copy(user="guest"),AccessProblem.Reason.NOT_OWNED)
        reject(f.copy(manual=true),AccessProblem.Reason.NOT_OWNED)
        reject(f.copy(archived=true),AccessProblem.Reason.NOT_OWNED)
        assertEquals(count,server.requestCount)
    }

    @Test
    fun redirectAndMalformedResponsesDoNotPassOrLeak() {
        server.enqueue(
            MockResponse().setResponseCode(302).setHeader("Location", server.url("/wrong"))
        )
        assertEquals(
            AccessProblem.Reason.SERVICE,
            assertThrows(AccessProblem::class.java) { service.sync(session) }.reason,
        )
        server.enqueue(MockResponse().setBody(Buffer().write(byteArrayOf(-1, 1, 2))))
        assertEquals(
            AccessProblem.Reason.CHANGED,
            assertThrows(AccessProblem::class.java) { service.sync(session) }.reason,
        )
        assertEquals(2, server.requestCount)
    }

    @Test
    fun errorsStopOnFirstResponseAndNeverRevealTheSession() {
        for (code in listOf(401, 403, 429, 500)) {
            server.enqueue(MockResponse().setResponseCode(code).setBody(session))
            val p = assertThrows(AccessProblem::class.java) { service.sync(session) }
            assertFalse(p.toString().contains(session))
            if (code == 429) assertEquals(AccessProblem.Reason.LIMITED, p.reason)
        }
        assertEquals(4, server.requestCount)
    }

    @Test
    fun anUnavailableScheduleCarriesOnlyTheRequestedDelay() {
        val later=java.time.Instant.ofEpochMilli(now+37*MINUTE).atZone(java.time.ZoneOffset.UTC)
        val date=java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME.format(later)
        server.enqueue(MockResponse().setResponseCode(429).setHeader("Retry-After"," 2700 "))
        server.enqueue(MockResponse().setResponseCode(503).setHeader("Retry-After",date))
        val limited=assertThrows(AccessProblem::class.java){service.sync(session)}
        assertEquals(45*MINUTE,limited.retryAfterMs)
        val unavailable=assertThrows(AccessProblem::class.java){service.sync(session)}
        assertEquals(37*MINUTE,unavailable.retryAfterMs)
        assertFalse(unavailable.toString().contains(date))
        assertEquals(0L,retryDelay(date,now+HOUR))
        for(value in listOf(null,"","-1","3.5","tomorrow",Long.MAX_VALUE.toString()))
            assertNull(retryDelay(value,now))
        assertEquals(2,server.requestCount)
    }

    @Test
    fun paginationRejectsRedirectAndCycle() {
        respond(page("https://example.invalid/v1/sync/full?x=y"))
        assertEquals(
            AccessProblem.Reason.PARTIAL,
            assertThrows(AccessProblem::class.java) { service.sync(session) }.reason,
        )
        repeat(2) { respond(page("/v1/sync/full?page=1")) }
        assertEquals(
            AccessProblem.Reason.PARTIAL,
            assertThrows(AccessProblem::class.java) { service.sync(session) }.reason,
        )
        assertEquals(3, server.requestCount)
    }

    @Test
    fun unreadableSecondPageCannotCommit() {
        respond(page("/v1/sync/full?page=2"))
        server.enqueue(MockResponse().setResponseCode(503))
        assertThrows(AccessProblem::class.java) { service.sync(session) }
        respond(refs().addData(member()).build())
        assertEquals(
            AccessProblem.Reason.IDENTITY,
            assertThrows(AccessProblem::class.java) { service.sync(session, "someone-else") }.reason,
        )
    }

    @Test
    fun websocketIsARefreshSignal() {
        val gotSignal = CountDownLatch(1)
        server.enqueue(
            MockResponse()
                .withWebSocketUpgrade(
                    object : WebSocketListener() {
                        override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                            val msg = FlightyWebsocketsClientMessage.parseFrom(bytes.toByteArray())
                            if (msg.registerSession.tokensList == listOf(session)) {
                                val signal =
                                    FlightyWebsocketsServerMessage.newBuilder()
                                        .setRequestSync(
                                            FlightyWebsocketsServerMessageRequestSync
                                                .getDefaultInstance()
                                        )
                                        .build()
                                webSocket.send(
                                    Buffer().write(signal.toByteArray()).readByteString()
                                )
                            }
                        }

                        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                            webSocket.close(1000, null)
                        }
                    }
                )
        )
        val socket = service.listen(session, { gotSignal.countDown() }, {})
        try {
            assertTrue(gotSignal.await(4, TimeUnit.SECONDS))
        } finally {
            socket.close(1000, null)
        }
    }
}
