package dev.airframe

/** Dimensions and details for the logbook illustrations. Units are drawing
 * coordinates on a 1000-unit page. Window marks suggest the length of a
 * cabin, not a particular airline's seat or exit configuration. */
internal enum class Nose { ROUND, POINTED, MASK, LONG, REGIONAL }
internal enum class WingTip { FENCE, SWEPT, SPLIT, RAKED, CURVED, STRAIGHT }
internal enum class Power { TWIN, QUAD, REAR, PROP }

internal enum class AircraftFamily(
    val height:Int, val depth:Int, val windows:Int, val nose:Nose,
    val wing:WingTip, val nacelle:Int, val mount:Power=Power.TWIN
) {
    A220(280,99,33,Nose.MASK,WingTip.CURVED,66),
    A319(300,112,29,Nose.ROUND,WingTip.FENCE,65),
    A320(282,101,34,Nose.ROUND,WingTip.FENCE,63),
    A320_NEO(282,101,34,Nose.ROUND,WingTip.CURVED,69),
    A321(253,89,42,Nose.ROUND,WingTip.FENCE,54),
    A321_NEO(253,89,42,Nose.ROUND,WingTip.CURVED,64),
    A330(248,88,49,Nose.ROUND,WingTip.SWEPT,55),
    A340(247,83,54,Nose.ROUND,WingTip.SWEPT,46,Power.QUAD),
    A350(250,88,54,Nose.MASK,WingTip.CURVED,62),
    A380(306,118,55,Nose.ROUND,WingTip.FENCE,51,Power.QUAD),
    B737_SHORT(293,106,29,Nose.POINTED,WingTip.SWEPT,56),
    B737(267,95,36,Nose.POINTED,WingTip.SWEPT,53),
    B737_LONG(250,89,41,Nose.POINTED,WingTip.SWEPT,51),
    B737_MAX(267,96,36,Nose.POINTED,WingTip.SPLIT,58),
    B737_MAX_LONG(249,88,41,Nose.POINTED,WingTip.SPLIT,54),
    B747(260,88,58,Nose.LONG,WingTip.SWEPT,47,Power.QUAD),
    B748(248,84,61,Nose.LONG,WingTip.RAKED,48,Power.QUAD),
    B757(250,83,45,Nose.POINTED,WingTip.SWEPT,52),
    B767(257,91,47,Nose.LONG,WingTip.SWEPT,59),
    B777(266,96,49,Nose.LONG,WingTip.RAKED,67),
    B777_LONG(238,87,58,Nose.LONG,WingTip.RAKED,61),
    B787(267,95,50,Nose.LONG,WingTip.CURVED,63),
    E_JET(298,101,31,Nose.REGIONAL,WingTip.SWEPT,62),
    REGIONAL_JET(277,88,30,Nose.REGIONAL,WingTip.SWEPT,56,Power.REAR),
    TURBOPROP(289,106,27,Nose.REGIONAL,WingTip.STRAIGHT,64,Power.PROP),
    JET(266,95,35,Nose.ROUND,WingTip.SWEPT,57);

    val jumbo get()=this==B747 || this==B748
    val tTail get()=mount==Power.PROP || mount==Power.REAR
    val chevrons get()=this==B737_MAX || this==B737_MAX_LONG || this==B787 || this==B748
}

/** Prefer the service's ICAO designator. Display names and IATA codes fill
 * gaps on older imports. A carrier or registration never determines type. */
internal fun Equipment.family():AircraftFamily {
    fun parse(raw:String):AircraftFamily? {
        val code=raw.uppercase().filter{it in 'A'..'Z' || it in '0'..'9'}
            .removePrefix("AIRBUS").removePrefix("BOEING").removePrefix("EMBRAER").removePrefix("BOMBARDIER")
        // Preserve ICAO designators while accepting display names like B737-900ER.
        val value=if (code.length>4 && code.startsWith("B7")) code.drop(1) else code
        return when {
            value.isEmpty()->null
            value.startsWith("A22") || value.startsWith("BCS") || value in listOf("221","223")->AircraftFamily.A220
            value.startsWith("A318") || value.startsWith("A319") || value in listOf("A19N","318","319")->AircraftFamily.A319
            value.startsWith("A320NEO") || value.startsWith("A3202") && value.endsWith("N") || value in listOf("A20N","32N")->AircraftFamily.A320_NEO
            value.startsWith("A320") || value in listOf("320","32A","32S","32X")->AircraftFamily.A320
            value.startsWith("A321NEO") || value.startsWith("A3212") && value.endsWith("N") || value.startsWith("A321LR") || value.startsWith("A321XLR") ||
                value in listOf("A21N","32Q")->AircraftFamily.A321_NEO
            value.startsWith("A321") || value in listOf("321","32B")->AircraftFamily.A321
            value.startsWith("A33") || value in listOf("330","332","333","338","339")->AircraftFamily.A330
            value.startsWith("A34") || value in listOf("340","342","343","345","346")->AircraftFamily.A340
            value.startsWith("A35") || value in listOf("350","351","359")->AircraftFamily.A350
            value.startsWith("A38") || value=="380" || value=="388"->AircraftFamily.A380
            value in listOf("B39M","B3XM","7M9","7MJ") || value.startsWith("737MAX9") ||
                value.startsWith("737MAX10") || value.startsWith("7379MAX") || value.startsWith("73710MAX")->AircraftFamily.B737_MAX_LONG
            value in listOf("B37M","B38M","7M7","7M8") ||
                value.startsWith("737") && value.contains("MAX")->AircraftFamily.B737_MAX
            value in listOf("B739","739") || value.startsWith("7379")->AircraftFamily.B737_LONG
            value in listOf("B735","B736","B737","735","736","73W","73G") ||
                value.startsWith("7377") || value.startsWith("7376")->AircraftFamily.B737_SHORT
            value.startsWith("B73") || value.startsWith("737") || value in listOf("738","73H")->AircraftFamily.B737
            value.startsWith("B748") || value.startsWith("7478") || value=="748"->AircraftFamily.B748
            value.startsWith("B74") || value.startsWith("747") || value=="744"->AircraftFamily.B747
            value.startsWith("B75") || value.startsWith("757") || value in listOf("752","753")->AircraftFamily.B757
            value.startsWith("B76") || value.startsWith("767") || value in listOf("762","763","764")->AircraftFamily.B767
            value in listOf("B77W","B773","B779","77W","773","779") ||
                value.startsWith("7773") || value.startsWith("7779")->AircraftFamily.B777_LONG
            value.startsWith("B77") || value.startsWith("777") || value in listOf("772","77L","77F")->AircraftFamily.B777
            value.startsWith("B78") || value.startsWith("787") || value in listOf("788","789","781")->AircraftFamily.B787
            value.startsWith("AT4") || value.startsWith("AT7") || value.startsWith("ATR") ||
                value.startsWith("DH8") || value.startsWith("DHC8") || value=="Q400" || value.startsWith("DASH8")->AircraftFamily.TURBOPROP
            value.startsWith("CRJ") || value.startsWith("ERJ1") && !value.startsWith("ERJ17") && !value.startsWith("ERJ19") || value in listOf("ERJ","ER3","ER4","E140","135","140","145") || value in listOf("E135","E145","E45X","E35L","MD80","MD81","MD82","MD83","MD87","MD88","MD90","B712")->AircraftFamily.REGIONAL_JET
            value.startsWith("ERJ17") || value.startsWith("ERJ19") || value.startsWith("E17") || value.startsWith("E19") || value.startsWith("E29") ||
                value in listOf("E75S","E75L","E70","E75","E90","E95","170","175","190","195","190E2","195E2")->AircraftFamily.E_JET
            else->null
        }
    }
    return parse(icao)?:parse(model)?:parse(statsName)?:parse(iata)?:AircraftFamily.JET
}
