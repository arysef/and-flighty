package dev.airframe

/** One schedule for screenshot comparisons, real-time video and gesture tests. */
internal class MotionTrips(private val repo:Repository, private val equipment:Equipment) {
    fun leg(id:Int,route:String,departure:Long,airline:String="AA",number:Int=400+id):Flight {
        val from=repo.index[route.take(3)]!!
        val to=repo.index[route.takeLast(3)]!!
        val miles=distanceMiles(from.pos,to.pos)
        val arrival=departure+(if(number==3)390 else 30+miles/8)*MINUTE
        fun at(t:Long)=Times(scheduled=t,actual=t.takeIf{it<System.currentTimeMillis()})
        return Flight("motion-$id",airline,number.toString(),"American Airlines",
            Stop(from,at(departure),at(departure+18*MINUTE),"8","1"),
            Stop(to,at(arrival),at(arrival-9*MINUTE),"4","43"),
            user="sample",equipment=equipment)
    }
    fun worldwide():Library {
        val calendar=calendar()
        val t=System.currentTimeMillis()
        val pacific=listOf("AKLDFW","DFWAKL","HNLSEA","NRTSEA","SEALHR","LHRAMS","CDGFRA","SJOJFK")
        val extra=pacific.mapIndexed{i,pair->leg(300+i,pair,t-(20L+i*19)*DAY,number=i+77)}
        return calendar.copy(local=calendar.local+extra)
    }
    fun calendar():Library {
        val routes=("JFKLAX LAXJFK JFKDFW LAXJFK DFWORD ORDLAX DFWSEA SEAJFK " +
            "JFKBOS JFKATL JFKLAX LAXORD SFOSEA SFOJFK SFOLAX JFKLAX DFWJFK DFWLAX DENJFK " +
            "DFWSFO SFOORD LASDFW ORDMSP LHRJFK JFKLHR CDGJFK LAXNRT LAXHNL " +
            "NRTSIN DFWFRA FRALHR YYZJFK LAXSEA DFWATL MEXDFW IAHDFW JFKMIA CLTJFK CLTLAX " +
            "JFKLAX LAXLAS ATLMIA PHXDFW DFWPHL PHXJFK DFWBNA ORDCLT DFWBOS JFKCDG JFKFCO " +
            "LAXLHR LHRDXB DXBSIN SINBKK SINSFO LAXSFO JFKMCO MCOATL ATLLAX BOSJFK " +
            "DFWSAN SANDEN SEADEN PHXSFO LAXJFK JFKLAX DFWORD YYZLAX SFOJFK").split(" ")
        val t=System.currentTimeMillis()
        val past=List(139){i->leg(i,routes[i%routes.size],t-(1+i*8L)*DAY)}
        val start=java.time.Instant.ofEpochMilli(t).atZone(java.time.ZoneId.of("America/New_York"))
            .plusHours(8).withMinute(0).withSecond(0).withNano(0).toInstant().toEpochMilli()
        val upcoming=leg(199,"JFKLAX",start,number=3)
        return Library(local=listOf(upcoming)+past,cloud=Snapshot(accountId="sample",refreshedAt=t))
    }
}
