package sk.domov.ovladanie

/*
 * Pravidlá z Tuya len na zobrazenie (od 1.84.0): ktoré pravidlá z aplikácie Smart Life sa týkajú zariadenia alebo miestnosti
 * a ako sa ukážu po slovensky. Domov ich nikdy nemení – vzniká tu len text. Parser a popis sú v TuyaImport.kt.
 * Súbor nepoužíva Android, testuje sa v JVM (tools/TuyaRulesViewTest.kt).
 */
object TuyaRulesView {
    const val NOTE = "Pravidlá sa nastavujú v aplikácii Smart Life. Domov ich iba zobrazuje."

    /** Čo toto zariadenie v pravidle robí. */
    enum class Part { TRIGGER, TARGET, OTHER }

    /** Jeden riadok zoznamu: pravidlo, názov, popis „Keď … → …“, doplnok (kto ho vykonáva, vypnuté) a úloha zariadenia. */
    data class Row(val rule: TuyaImport.Imported, val title: String, val text: String, val note: String, val part: Part)

    /** Názov pravidla z Tuya; bez názvu popis. */
    fun title(r: TuyaImport.Imported): String = r.first.p.name.trim().ifBlank { "Pravidlo bez názvu" }

    /** Doplnok pod popisom: „Vypnuté v Smart Life · Vykonáva brána sama, aj bez internetu“. */
    fun note(r: TuyaImport.Imported): String = listOfNotNull(
        if (r.enabled) null else "Vypnuté v Smart Life",
        TuyaImport.modeText(r.mode).takeIf { r.mode.isNotBlank() },
        r.unresolved.takeIf { it.isNotEmpty() }?.let { "časť zariadení nie je v appke Domov" },
    ).joinToString(" · ")

    fun partOf(r: TuyaImport.Imported, d: Device): Part {
        val ids = TuyaImport.DeviceMatch.ids(d)
        val s = r.first
        return when {
            s.trigDev in ids -> Part.TRIGGER
            s.targetDev in ids -> Part.TARGET
            else -> Part.OTHER
        }
    }

    private fun row(r: TuyaImport.Imported, part: Part) = Row(r, title(r), r.summary, note(r), part)

    /** Pravidlá, ktoré sa týkajú zariadenia (spúšťa ich, ovláda ho, alebo je v nich inak); najprv tie, ktoré spúšťa. */
    fun forDevice(rules: List<TuyaImport.Imported>, d: Device): List<Row> {
        val ids = TuyaImport.DeviceMatch.ids(d)
        return rules.filter { r -> r.devices.any { it in ids } }
            .map { row(it, partOf(it, d)) }
            .sortedWith(compareBy({ it.part.ordinal }, { it.title.lowercase() }))
    }

    /** Pravidlá, ktoré sa týkajú aspoň jedného zariadenia miestnosti. */
    fun forRoom(rules: List<TuyaImport.Imported>, room: SceneRoom, devices: List<Device>): List<Row> =
        rules.filter { TuyaImport.touchesRoom(it, room, devices) }
            .map { row(it, Part.OTHER) }
            .sortedBy { it.title.lowercase() }

    fun partText(p: Part): String? = when (p) {
        Part.TRIGGER -> "toto zariadenie ho spúšťa"
        Part.TARGET -> "toto zariadenie ovláda"
        Part.OTHER -> null
    }

    /** „3 pravidlá“ / „1 pravidlo“ / „žiadne pravidlo“. */
    fun countText(n: Int): String = if (n == 0) "žiadne pravidlo" else "$n ${BackupSummary.plural(n, "pravidlo", "pravidlá", "pravidiel")}"
}
