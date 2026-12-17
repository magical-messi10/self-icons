package app.quietrelay.android.core

data class Destination(
    val id: String,
    val route: RelayTarget,
    val name: String,
    val keyVersion: Long = 1,
    val available: Boolean = true,
    val lockedChecked: Boolean = false,
    val unlockedChecked: Boolean = false
) {
    val verified: Boolean get() = lockedChecked && unlockedChecked
    fun rotated(route: RelayTarget = this.route, name: String = this.name) =
        copy(route = route, name = name, keyVersion = keyVersion + 1, lockedChecked = false, unlockedChecked = false)
}

data class DeviceBook(val devices: List<Destination> = emptyList(), val primaryId: String? = null) {
    val primary: Destination? get() = primaryId?.let(::find)
    fun find(id: String): Destination? = devices.firstOrNull { it.id == id }
    fun selectedForDelivery(): Destination? = primary?.takeIf { it.available }
    fun select(id: String): DeviceBook? = find(id)?.takeIf { it.available }?.let { copy(primaryId = id) }
    fun save(device: Destination): DeviceBook? {
        val previous = find(device.id)
        if (previous == null && devices.size >= Limit) return null
        val next = if (previous == null) devices + device else devices.map { if (it.id == device.id) device else it }
        return copy(devices = next, primaryId = if (devices.isEmpty()) device.id else primaryId)
    }
    fun remove(id: String): DeviceBook = copy(devices = devices.filterNot { it.id == id },
        primaryId = primaryId?.takeUnless { it == id })
    companion object { const val Limit = 8 }
}
