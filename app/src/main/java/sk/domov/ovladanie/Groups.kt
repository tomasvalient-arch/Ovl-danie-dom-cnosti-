package sk.domov.ovladanie

/**
 * Skupiny zariadení na hlavnej obrazovke (Svetlá, Zásuvky… a vlastné skupiny, napr. miestnosti).
 * Čistý Kotlin bez Androidu, aby sa dal otestovať aj mimo telefónu.
 */
object Groups {
    const val LIGHTS = "Svetlá"
    const val SOCKETS = "Zásuvky"
    const val APPLIANCES = "Spotrebiče"
    const val SENSORS = "Senzory"
    const val OTHER = "Ostatné"

    /** Automatické skupiny v poradí, v akom sa zobrazujú. */
    val AUTO = listOf(LIGHTS, SOCKETS, APPLIANCES, SENSORS, OTHER)

    fun autoGroup(kind: AutoKind): String = when (kind) {
        AutoKind.LIGHT -> LIGHTS
        AutoKind.SOCKET -> SOCKETS
        AutoKind.FAN, AutoKind.FRYER, AutoKind.HEATER, AutoKind.THERMOSTAT -> APPLIANCES
        AutoKind.SENSOR, AutoKind.GATEWAY -> SENSORS
        AutoKind.COVER, AutoKind.OTHER, AutoKind.UNKNOWN -> OTHER
    }

    /** Skupina zariadenia: vlastná (napr. miestnosť), inak automatická podľa druhu. */
    fun groupOf(d: Device, values: Map<String, Any>): String =
        d.group.trim().ifBlank { autoGroup(AutoDevices.kind(d, values)) }

    /**
     * Rozdelí zariadenia do skupín. Vlastné skupiny (miestnosti) idú prvé v poradí, v akom sa v zozname objavia,
     * potom automatické Svetlá, Zásuvky, Spotrebiče, Ostatné. V skupine platí poradie zo zoznamu zariadení.
     * Prázdne skupiny sa vynechajú. S [roomOrder] (názvy miestností v ich poradí, od 1.76.0) idú miestnosti v tomto poradí
     * a ostatné vlastné skupiny za nimi; zariadenia bez miestnosti ostanú v automatických skupinách (Svetlá, Zásuvky…).
     */
    fun arrange(devices: List<Device>, values: (Device) -> Map<String, Any>): List<Pair<String, List<Device>>> = arrange(devices, emptyList(), values)

    fun arrange(devices: List<Device>, roomOrder: List<String>, values: (Device) -> Map<String, Any>): List<Pair<String, List<Device>>> {
        val byGroup = LinkedHashMap<String, MutableList<Device>>()
        devices.forEach { d -> byGroup.getOrPut(groupOf(d, values(d))) { mutableListOf() } += d }
        val order = roomOrder.map { it.trim().lowercase() }
        val custom = byGroup.keys.filter { it !in AUTO }.sortedBy { g -> order.indexOf(g.trim().lowercase()).let { if (it < 0) Int.MAX_VALUE else it } }
        return (custom + AUTO.filter { it in byGroup }).map { it to byGroup.getValue(it).toList() }
    }

    /**
     * Od 1.77.0: miestnosti ([rooms] = názov → Device ID členov, v poradí miestností) idú prvé, každá so svojimi zariadeniami
     * v poradí zoznamu – zariadenie vo viacerých miestnostiach je v každej z nich. Zariadenia bez miestnosti sa rozdelia
     * ako doteraz (vlastné skupiny, potom Svetlá, Zásuvky…). Prázdne miestnosti sa vynechajú.
     */
    fun arrangeRooms(devices: List<Device>, rooms: List<Pair<String, Set<String>>>, values: (Device) -> Map<String, Any>): List<Pair<String, List<Device>>> {
        val out = ArrayList<Pair<String, MutableList<Device>>>()
        val inRoom = HashSet<String>()
        for ((name, ids) in rooms) {
            val list = devices.filter { it.devId in ids }
            if (list.isEmpty()) continue
            inRoom += list.map { it.id }
            val same = out.indexOfFirst { it.first.trim().equals(name.trim(), ignoreCase = true) }
            if (same >= 0) list.forEach { d -> if (out[same].second.none { it.id == d.id }) out[same].second += d } else out += name to list.toMutableList()
        }
        for ((g, list) in arrange(devices.filter { it.id !in inRoom }, values)) {
            val same = out.indexOfFirst { it.first.trim().equals(g.trim(), ignoreCase = true) }
            if (same >= 0) out[same].second += list else out += g to list.toMutableList()
        }
        return out.map { it.first to it.second.toList() }
    }

    /** Názvy vlastných skupín (na výber pri presune). */
    fun customGroups(devices: List<Device>): List<String> =
        devices.map { it.group.trim() }.filter { it.isNotEmpty() && it !in AUTO }.distinct()

    /**
     * Posunie zariadenie v rámci jeho skupiny o [delta] (-1 = dopredu, +1 = dozadu): vymení sa so susedom
     * z tej istej skupiny. Ostatné zariadenia ostanú na mieste. Ak sa nedá posunúť, vráti pôvodný zoznam.
     */
    fun move(devices: List<Device>, id: String, delta: Int, values: (Device) -> Map<String, Any>): List<Device> {
        val i = devices.indexOfFirst { it.id == id }
        if (i < 0 || delta == 0) return devices
        val group = groupOf(devices[i], values(devices[i]))
        val same = devices.indices.filter { groupOf(devices[it], values(devices[it])) == group }
        val pos = same.indexOf(i)
        val target = pos + if (delta < 0) -1 else 1
        if (target !in same.indices) return devices
        val j = same[target]
        val list = devices.toMutableList()
        list[i] = devices[j]
        list[j] = devices[i]
        return list
    }

    /** Presunie zariadenie do skupiny ("" = späť do automatickej) a zaradí ho na koniec. */
    fun setGroup(devices: List<Device>, id: String, group: String): List<Device> {
        val d = devices.find { it.id == id } ?: return devices
        val g = group.trim().let { if (it in AUTO) "" else it }
        return devices.filterNot { it.id == id } + d.copy(group = g)
    }

    /** „2 z 3 zapnuté“ */
    fun onText(on: Int, total: Int): String = if (total == 0) "" else "$on z $total zapnuté"
}
