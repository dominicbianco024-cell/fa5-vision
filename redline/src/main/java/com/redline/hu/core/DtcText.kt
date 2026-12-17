package com.redline.hu.core

/** Plain-English text for the codes a Civic is likely to throw. Unknown codes get a category. */
object DtcText {
    private val map: Map<String, String> = mapOf(
        "P0010" to "VTC oil control solenoid circuit", "P0011" to "Cam timing over-advanced (VTC)",
        "P0012" to "Cam timing over-retarded (VTC)", "P0016" to "Crank / cam correlation",
        "P0030" to "O2 heater control circuit (front)", "P0036" to "O2 heater control circuit (rear)",
        "P0068" to "MAP / throttle correlation", "P0101" to "MAF range / performance",
        "P0102" to "MAF circuit low", "P0103" to "MAF circuit high",
        "P0106" to "MAP range / performance", "P0107" to "MAP circuit low",
        "P0108" to "MAP circuit high", "P0111" to "Intake air temp range",
        "P0112" to "Intake air temp sensor low", "P0113" to "Intake air temp sensor high",
        "P0116" to "Coolant temp range / performance", "P0117" to "Coolant temp sensor low",
        "P0118" to "Coolant temp sensor high", "P0121" to "Throttle sensor range",
        "P0122" to "Throttle sensor A low", "P0123" to "Throttle sensor A high",
        "P0125" to "Engine slow to reach closed loop", "P0128" to "Thermostat stuck open / slow warm-up",
        "P0130" to "Front O2 sensor circuit", "P0131" to "Front O2 sensor low voltage",
        "P0132" to "Front O2 sensor high voltage", "P0133" to "Front O2 sensor slow response",
        "P0134" to "Front O2 sensor no activity", "P0135" to "Front O2 heater circuit",
        "P0136" to "Rear O2 sensor circuit", "P0137" to "Rear O2 sensor low voltage",
        "P0138" to "Rear O2 sensor high voltage", "P0139" to "Rear O2 sensor slow response",
        "P0141" to "Rear O2 heater circuit", "P0171" to "System too lean (bank 1)",
        "P0172" to "System too rich (bank 1)", "P0201" to "Injector 1 circuit",
        "P0202" to "Injector 2 circuit", "P0203" to "Injector 3 circuit", "P0204" to "Injector 4 circuit",
        "P0217" to "Engine over temperature", "P0219" to "Engine over-speed",
        "P0222" to "Throttle sensor B low", "P0223" to "Throttle sensor B high",
        "P0234" to "Turbo overboost", "P0299" to "Turbo underboost",
        "P0300" to "Random / multiple misfire", "P0301" to "Cylinder 1 misfire",
        "P0302" to "Cylinder 2 misfire", "P0303" to "Cylinder 3 misfire", "P0304" to "Cylinder 4 misfire",
        "P0325" to "Knock sensor circuit", "P0335" to "Crank position sensor circuit",
        "P0339" to "Crank position sensor intermittent", "P0340" to "Cam position sensor circuit",
        "P0341" to "Cam position sensor range", "P0344" to "Cam position sensor intermittent",
        "P0351" to "Ignition coil 1 circuit", "P0352" to "Ignition coil 2 circuit",
        "P0353" to "Ignition coil 3 circuit", "P0354" to "Ignition coil 4 circuit",
        "P0401" to "EGR flow insufficient", "P0420" to "Catalyst efficiency low",
        "P0441" to "EVAP purge flow incorrect", "P0442" to "EVAP small leak",
        "P0443" to "EVAP purge valve circuit", "P0446" to "EVAP vent control",
        "P0451" to "EVAP pressure sensor range", "P0452" to "EVAP pressure sensor low",
        "P0453" to "EVAP pressure sensor high", "P0455" to "EVAP large leak (gas cap?)",
        "P0456" to "EVAP very small leak", "P0457" to "EVAP leak — fuel cap loose",
        "P0496" to "EVAP flow during non-purge", "P0497" to "EVAP low purge flow",
        "P0500" to "Vehicle speed sensor", "P0505" to "Idle control system",
        "P0506" to "Idle speed lower than expected", "P0507" to "Idle speed higher than expected",
        "P0508" to "Idle air control circuit low", "P0511" to "Idle air control circuit",
        "P0562" to "System voltage low", "P0563" to "System voltage high",
        "P0601" to "ECM memory checksum", "P0606" to "ECM processor fault",
        "P0700" to "Transmission system fault", "P0715" to "Input speed sensor",
        "P0720" to "Output speed sensor", "P0841" to "Trans fluid pressure switch",
        "P1009" to "VTC advance malfunction", "P1077" to "Intake manifold runner (IMRC) low",
        "P1078" to "Intake manifold runner (IMRC) stuck", "P1128" to "MAP lower than expected",
        "P1129" to "MAP higher than expected", "P1149" to "Front A/F sensor range",
        "P1157" to "Front A/F sensor circuit", "P1166" to "Front A/F sensor heater",
        "P1167" to "Front A/F sensor heater system", "P1259" to "VTEC system malfunction",
        "P1297" to "ELD circuit low", "P1298" to "ELD circuit high",
        "P1361" to "TDC sensor intermittent", "P1362" to "TDC sensor no signal",
        "P1381" to "Cyl position sensor intermittent", "P1382" to "Cyl position sensor no signal",
        "P1456" to "EVAP leak — fuel tank side", "P1457" to "EVAP leak — canister side",
        "P1491" to "EGR valve lift insufficient", "P1498" to "EGR valve lift sensor high",
        "P1519" to "Idle air control valve", "P1607" to "ECM internal circuit",
        "P1659" to "ETCS relay circuit", "P2101" to "Throttle actuator control motor",
        "P2118" to "Throttle actuator motor current", "P2122" to "Pedal sensor D low",
        "P2127" to "Pedal sensor E low", "P2135" to "Throttle sensor A/B correlation",
        "P2138" to "Pedal sensor D/E correlation", "P2183" to "Coolant temp sensor 2 range",
        "P2195" to "A/F sensor stuck lean", "P2196" to "A/F sensor stuck rich",
        "P2227" to "Baro sensor range", "P2228" to "Baro sensor low", "P2229" to "Baro sensor high",
        "P2238" to "A/F sensor circuit low", "P2252" to "A/F sensor reference low",
        "P2261" to "Bypass valve (BOV) mechanical", "P2263" to "Turbo boost system performance",
        "P2413" to "EGR system performance", "P2422" to "EVAP vent valve stuck closed",
        "P2610" to "ECM internal engine-off timer", "P2646" to "VTEC oil pressure switch stuck off",
        "P2647" to "VTEC oil pressure switch stuck on", "P2648" to "VTEC solenoid circuit low",
        "P2649" to "VTEC solenoid circuit high", "U0073" to "CAN bus off",
        "U0100" to "Lost communication with ECM", "U0101" to "Lost communication with TCM",
        "U0121" to "Lost communication with ABS", "U0155" to "Lost communication with gauges",
    )

    fun describe(code: String): String = map[code] ?: when {
        code.startsWith("P03") -> "Ignition / misfire"
        code.startsWith("P04") -> "Emissions control"
        code.startsWith("P01") || code.startsWith("P02") -> "Fuel and air metering"
        code.startsWith("P05") -> "Speed / idle control"
        code.startsWith("P06") -> "Computer / output circuit"
        code.startsWith("P07") || code.startsWith("P08") -> "Transmission"
        code.startsWith("P1") || code.startsWith("P3") -> "Honda-specific powertrain code"
        code.startsWith("P2") -> "Powertrain"
        code.startsWith("U") -> "Network communication"
        code.startsWith("B") -> "Body"
        code.startsWith("C") -> "Chassis"
        else -> "Unknown code"
    }
}
