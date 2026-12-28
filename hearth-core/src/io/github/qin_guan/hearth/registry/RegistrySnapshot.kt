package io.github.qin_guan.hearth.registry

/**
 * An immutable, consistent view of the Home Assistant registries.
 *
 * The `entities…` lookups leave out disabled entities, which have no state.
 */
public data class RegistrySnapshot(
    val areas: Map<String, Area> = emptyMap(),
    val floors: Map<String, Floor> = emptyMap(),
    val labels: Map<String, Label> = emptyMap(),
    val devices: Map<String, Device> = emptyMap(),
    /** Entity registrations by entity id. */
    val entities: Map<String, EntityRegistration> = emptyMap(),
) {
    private val enabled by lazy { entities.values.filter { it.disabledBy == null } }
    private val entityIdsByArea by lazy {
        enabled.groupBy({ effectiveAreaId(it) }, { it.entityId })
    }
    private val entityIdsByDevice by lazy { enabled.groupBy({ it.deviceId }, { it.entityId }) }

    public fun area(id: String): Area? = areas[id]
    public fun floor(id: String): Floor? = floors[id]
    public fun label(id: String): Label? = labels[id]
    public fun device(id: String): Device? = devices[id]
    public fun entry(entityId: String): EntityRegistration? = entities[entityId]

    /** The device [entityId] belongs to. */
    public fun deviceOf(entityId: String): Device? = entities[entityId]?.deviceId?.let(::device)

    /** The entity's own area, or else its device's. */
    public fun areaOf(entityId: String): Area? = entities[entityId]?.let(::effectiveAreaId)?.let(::area)

    /** The floor of [areaOf]. */
    public fun floorOf(entityId: String): Floor? = areaOf(entityId)?.floorId?.let(::floor)

    /** Labels attached to the entity itself (not those of its device or area). */
    public fun labelsOf(entityId: String): List<Label> =
        entities[entityId]?.labels.orEmpty().mapNotNull(::label)

    /** Entities assigned to the area, directly or through their device. */
    public fun entitiesInArea(areaId: String): List<String> = entityIdsByArea[areaId].orEmpty()

    public fun entitiesOnDevice(deviceId: String): List<String> = entityIdsByDevice[deviceId].orEmpty()

    /** Entities that carry the label themselves. */
    public fun entitiesWithLabel(labelId: String): List<String> =
        enabled.filter { labelId in it.labels }.map { it.entityId }

    public fun areasOnFloor(floorId: String): List<Area> = areas.values.filter { it.floorId == floorId }

    public fun devicesInArea(areaId: String): List<Device> = devices.values.filter { it.areaId == areaId }

    public fun entitiesOnFloor(floorId: String): List<String> =
        areasOnFloor(floorId).flatMap { entitiesInArea(it.id) }

    private fun effectiveAreaId(entry: EntityRegistration): String? =
        entry.areaId ?: entry.deviceId?.let(::device)?.areaId
}
