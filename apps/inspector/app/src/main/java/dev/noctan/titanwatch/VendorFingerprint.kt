package dev.noctan.titanwatch

import java.util.UUID

/**
 * Guesses which watch SDK (and so which chip family) a watch uses, from the
 * GATT service and characteristic UUIDs it exposes. Each rule says where the
 * UUID was seen, so a match is evidence, not proof.
 */
object VendorFingerprint {

    data class Rule(val label: String, val evidence: String, val matches: (String) -> Boolean)
    data class Match(val label: String, val evidence: String, val uuids: List<String>)

    private fun short(hex: String): (String) -> Boolean {
        val full = "0000${hex.lowercase()}-0000-1000-8000-00805f9b34fb"
        return { it == full }
    }

    private val rules = listOf(
        Rule("IDO (VeryFit-family SDK)",
            "Service 0x0AF0, write 0x0AF1/0x0AF6, notify 0x0AF2/0x0AF7 in IDO's public Flutter SDK",
            { it.startsWith("00000af") && it.endsWith("-0000-1000-8000-00805f9b34fb") }),
        Rule("Realtek chip (RTL87xx OTA/DFU)",
            "UUIDs ending -3c17-d293-8e48-14fe2e4da212 appear in Realtek's RTKOTASDK",
            { it.endsWith("-3c17-d293-8e48-14fe2e4da212") }),
        Rule("FitCloud / HTangSmart SDK (Realtek based)",
            "Nordic-UART-style 6e400001..3 service is in FitCloudKit, alongside Realtek DFU",
            { it.startsWith("6e40000") && it.endsWith("-b5a3-f393-e0a9-e50e25dcca8d") }),
        Rule("JieLi chip (RCSP)",
            "Service 0xAE00 with 0xAE01 write and 0xAE02 notify is JieLi's RCSP profile",
            { short("ae00")(it) || short("ae01")(it) || short("ae02")(it) }),
        Rule("Moyoung / DaFit SDK",
            "Service 0xFEEA is used by DaFit-family watches",
            short("feea")),
        Rule("IDO Henxuan variant",
            "Service 0x0800, write 0x0814, notify 0x0813 in IDO's SDK",
            { short("0800")(it) || short("0813")(it) || short("0814")(it) }),
        Rule("Nordic DFU",
            "0xFE59 or 00001530-1212-efde-1523-785feabcd123 is Nordic's DFU service",
            { short("fe59")(it) || it.startsWith("00001530-1212-efde-1523-785feabcd123") }),
    )

    fun match(uuids: Collection<UUID>): List<Match> {
        val all = uuids.map { it.toString().lowercase() }
        return rules.mapNotNull { r ->
            val hits = all.filter(r.matches)
            if (hits.isEmpty()) null else Match(r.label, r.evidence, hits.distinct())
        }
    }

    private val standardNames = mapOf(
        "1800" to "Generic Access", "1801" to "Generic Attribute",
        "180a" to "Device Information", "180f" to "Battery", "180d" to "Heart Rate",
        "1805" to "Current Time", "2a19" to "Battery Level",
        "2a24" to "Model Number", "2a25" to "Serial Number", "2a26" to "Firmware Revision",
        "2a27" to "Hardware Revision", "2a28" to "Software Revision", "2a29" to "Manufacturer Name",
        "2a00" to "Device Name", "2902" to "Notify config",
    )

    fun name(uuid: UUID): String {
        val s = uuid.toString().lowercase()
        if (s.startsWith("0000") && s.endsWith("-0000-1000-8000-00805f9b34fb")) {
            val hex = s.substring(4, 8)
            return standardNames[hex]?.let { "0x${hex.uppercase()} $it" } ?: "0x${hex.uppercase()}"
        }
        return s
    }
}
