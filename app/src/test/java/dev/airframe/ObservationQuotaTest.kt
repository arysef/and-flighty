package dev.airframe

import kotlinx.coroutines.*
import okhttp3.mockwebserver.*
import org.junit.Assert.*
import org.junit.Test

class ObservationQuotaTest {
    private class Counts(var state:ObservationLimit=ObservationLimit()):ObservationLedger {
        var writable=true
        override fun read()=state
        override fun commit(value:ObservationLimit):Boolean {
            if(!writable)return false
            state=value
            return true
        }
    }
    @Test fun sharedCountsAreAtomicAtTheCapAndDoNotRenewOnClockRollback()=runBlocking{
        val db=Counts(ObservationLimit(80,476))
        val t=80*DAY+3*HOUR
        val admitted=List(12){async(Dispatchers.Default){ObservationQuota(db).reserve(t)}}.awaitAll()
        assertEquals(4,admitted.count{it})
        assertEquals(ObservationLimit(80,480),db.state)
        assertFalse(ObservationQuota(db).reserve(t-DAY))
        assertTrue(ObservationQuota(db).reserve(81*DAY))
        assertEquals(ObservationLimit(81,1),db.state)
        assertFalse(ObservationQuota(db).reserve(t))
    }

    @Test fun unavailableFirstAddressDoesNotSuppressOtherAddressesOrDoubleBillTheRequest()=runBlocking{
        val db=Counts()
        val v4=java.net.InetAddress.getByName("127.0.0.1")
        val v6=java.net.InetAddress.getByName("::1")
        val resolver=object:okhttp3.Dns{
            override fun lookup(hostname:String):List<java.net.InetAddress>{
                require(hostname=="feed.test")
                return listOf(v6,v4)
            }
        }
        val time=20_089*DAY
        val area=TrafficArea.airport(CoreTest.shared["JFK"]!!)!!
        MockWebServer().use {server->
            server.start(v4,0)
            server.enqueue(MockResponse().setBody("""{"ac":[],"now":$time}"""))
            val url=server.url("/").newBuilder().host("feed.test").build()
            val source=PublicPositions(url,ObservationQuota(db),resolver){time}
            assertNotNull(source.traffic(area))
            assertEquals(1,server.requestCount)
            assertEquals(1,db.state.used)
        }
    }

    @Test fun oneQuotaReservationIsGoodForOneHttpRequest()=runBlocking{
        val db=Counts()
        val time=20_088*DAY
        val area=TrafficArea.airport(CoreTest.shared["JFK"]!!)!!
        MockWebServer().use {server->
            server.enqueue(MockResponse().setResponseCode(408))
            server.enqueue(MockResponse().setBody("""{"ac":[],"now":$time}"""))
            val source=PublicPositions(server.url("/"),ObservationQuota(db)){time}
            assertNull(source.traffic(area))
            assertEquals(1,server.requestCount)
            assertEquals(1,db.state.used)
        }
    }

    @Test fun reopeningCannotResetABackoffEvenAtTheDayBoundary()=runBlocking{
        val db=Counts()
        MockWebServer().use { server ->
            var time=10*DAY-MINUTE
            val area=TrafficArea.airport(CoreTest.shared["JFK"]!!)!!
            fun reopen()=PublicPositions(server.url("/"),ObservationQuota(db)){time}
            server.enqueue(MockResponse().setResponseCode(429).setHeader("Retry-After","600"))
            server.enqueue(MockResponse().setResponseCode(503))
            server.enqueue(MockResponse().setBody("{}"))
            reopen().apply {traffic(area);clear()}
            assertEquals(1,server.requestCount)
            assertEquals(ObservationLimit(9,1,time+10*MINUTE),db.state)
            time+=9*MINUTE
            reopen().traffic(area)
            assertEquals(1,server.requestCount)
            time+=MINUTE
            reopen().traffic(area)
            assertEquals(ObservationLimit(10,1,time+5*MINUTE),db.state)
            time+=6*MINUTE
            db.writable=false
            reopen().traffic(area)
            assertEquals(2,server.requestCount)
            db.writable=true
            reopen().traffic(area)
            assertEquals(ObservationLimit(10,2),db.state)
            assertEquals(3,server.requestCount)
        }
    }
}
