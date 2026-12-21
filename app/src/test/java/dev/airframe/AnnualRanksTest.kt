package dev.airframe

import dev.airframe.wire.Wire.*
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPOutputStream
import org.junit.Assert.*
import org.junit.Test

internal class AnnualRanksTest {
    private fun series(metric:Int,vararg scores:Pair<Int,Long>)=
        CLIUserStatsDistributionsProtoMetricThresholds.newBuilder().setMetric(metric).apply{
            scores.forEach{(percent,score)->addThresholds(CLIUserStatsDistributionsProtoThreshold
                .newBuilder().setTopPercent(percent).setValue(score))}
        }
    private fun data()=CLIUserStatsDistributionsProto.newBuilder().setYear(2026)
        .setCalculationVersion(1).setSchemaVersion(1)
        .addThresholds(series(0,10 to 20L,50 to 10L,1 to 60L,20 to 16L))
        .addThresholds(series(3,1 to 30_000L,8 to 90_000L))
        .addAirlineThresholds(CLIUserStatsDistributionsProtoAirline.newBuilder().setAirlineId("ZX-ID")
            .addThresholds(series(0,3 to 30L)))
        .addAirportThresholds(CLIUserStatsDistributionsProtoAirport.newBuilder().setAirportId("ABCD")
            .setFlightCount(series(0,8 to 25L)))

    @Test fun isolatedThresholdsAndStrictYears() {
        val r=AnnualRanks.decode(data().build().toByteArray(),2026)!!
        assertEquals(10,r.top(2026,YearMetric.FLIGHTS,20))
        assertEquals(1,r.top(2026,YearMetric.FLIGHTS,60))
        assertNull(r.top(2025,YearMetric.FLIGHTS,90))
        assertNull(r.top(2026,YearMetric.FLIGHTS,15))
        assertNull(r.top(2026,YearMetric.COUNTRIES,60))
        assertEquals(8,r.top(2026,YearMetric.SHORTEST,89_450))
        assertNull(r.top(2026,YearMetric.SHORTEST,0))
        assertEquals(3,r.top(2026,YearMetric.FLIGHTS,31,airline="zx-id"))
        assertEquals(8,r.top(2026,YearMetric.FLIGHTS,31,airport="abcd"))
        assertNull(r.top(2026,YearMetric.FLIGHTS,100,airline="unknown"))
        assertNull(r.top(2026,YearMetric.FLIGHTS,100,airline="ZX-ID",airport="ABCD"))
    }
    @Test fun rejectInvalidAndConflictingThresholds(){
        val bytes=data().addThresholds(series(1,1 to 900L,10 to 910L))
            .addThresholds(series(2,5 to 120L,5 to 110L)).build().toByteArray()
        val out=ByteArrayOutputStream()
        GZIPOutputStream(out).use{it.write(bytes)}
        val r=AnnualRanks.decode(out.toByteArray(),2026)!!
        assertNull(r.top(2026,YearMetric.METERS,900_000L))
        assertNull(r.top(2026,YearMetric.SECONDS,6000L))
        assertNull(AnnualRanks.decode(bytes,2025))
        assertNull(AnnualRanks.decode(data().setSchemaVersion(9).build().toByteArray(),2026))
        assertNull(AnnualRanks.decode(bytes.copyOf(7),2026))
    }
}
