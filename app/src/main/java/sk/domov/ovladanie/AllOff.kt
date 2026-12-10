package sk.domov.ovladanie

/**
 * Všetko vypnúť: výber zariadení, príkazy a kroky podľa SafeOff (rovnaké ako pri odchode).
 * Čistý Kotlin bez Androidu.
 */
object AllOff {
    /** Všetko vypnúť: rovnaký výber ako pri odchode (predvolene svetlá a zásuvky, spotrebiče len ak sú vybrané). */
    fun allOffIds(cfg: PresenceConfig, devices: List<Device>, values: (Device) -> Map<String, Any>): Set<String> {
        val ids = AutoDevices.departIds(cfg, devices, values)
        return devices.filter { it.id in ids && AutoDevices.canDepart(AutoDevices.kind(it, values(it))) }.map { it.id }.toSet()
    }

    /**
     * Lokálny príkaz na vypnutie: hlavný vypínač, pri viacnásobnej zásuvke všetky vypínače, pri svetle s dvoma zdrojmi
     * aj vypínače sekcií. Null = zariadenie nemá čo vypnúť (alebo sa nevypína, napr. rolety).
     */
    fun offCommand(d: Device, values: Map<String, Any>): Map<String, Any>? {
        val kind = AutoDevices.kind(d, values)
        if (!AutoDevices.canDepart(kind)) return null
        // fritéza: hlavný vypínač sa hromadne nikdy neposiela (BH-AF2 zápis berie ako tlačidlo a spustí program) – pozri SafeOff
        if (SafeOff.looksLikeFryer(d, values)) return null
        val cmd = LinkedHashMap<String, Any>()
        // svetlo s viacerými zdrojmi: vypnúť všetky (hlavné aj podhľad)
        LightChannels.detect(d, values)?.let { ml -> return LightChannels.allOff(ml, values).ifEmpty { null } }
        // len istý vypínač; odhad „prvá zapnutá/vypnutá hodnota“ len pri svetlách a zásuvkách
        (SafeOff.certainPower(d, values) ?: powerDpOf(d, values)?.takeIf { kind == AutoKind.LIGHT || kind == AutoKind.SOCKET })
            ?.let { cmd[it] = false }
        val t = if (Light.detect(values) == null) Templates.detect(values, d.schema, d.category) else null
        if (t is SocketTemplate) t.switches.filter { values[it] is Boolean }.forEach { cmd[it] = false }
        listOf(d.whiteSwitchDp.trim(), d.colourSwitchDp.trim()).filter { values[it] is Boolean }.forEach { cmd[it] = false }
        return cmd.ifEmpty { null }
    }

    /** Plán Všetko vypnúť (hodnoty z pamäte, rizikové sa vynechajú). */
    fun allOffPlan(cfg: PresenceConfig, devices: List<Device>, values: (Device) -> Map<String, Any>): List<Pair<Device, Map<String, Any>>> =
        sends(allOffSteps(cfg, devices, values) { false })

    /** Kroky Všetko vypnúť. */
    fun allOffSteps(cfg: PresenceConfig, devices: List<Device>, values: (Device) -> Map<String, Any>, fresh: (Device) -> Boolean): List<OffStep> {
        val ids = allOffIds(cfg, devices, values)
        return devices.filter { it.id in ids }.map { d -> SafeOff.offStep(d, values(d), fresh(d)) }
    }

    fun sends(steps: List<OffStep>): List<Pair<Device, Map<String, Any>>> =
        steps.filterIsInstance<OffStep.Send>().map { it.device to it.cmd }
}
