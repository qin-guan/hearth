package io.github.qin_guan.hearth.protocol

import io.github.qin_guan.hearth.json.HaJson
import kotlin.test.Test
import kotlin.test.assertEquals

class TargetTest {
    private fun encode(target: Target) = HaJson.encodeToString(Target.serializer(), target)

    @Test
    fun `empty lists are not serialized, even when passed explicitly`() {
        assertEquals("{}", encode(Target()))
        assertEquals("""{"area_id":["kitchen"]}""", encode(Target(entityIds = emptyList(), areaIds = listOf("kitchen"))))
    }

    @Test
    fun `floors use floor_id`() {
        assertEquals("""{"floor_id":["ground","first"]}""", encode(Target.floors("ground", "first")))
    }

    @Test
    fun `plus unions every kind of target without duplicates`() {
        val combined = Target.entities("light.a") + Target.areas("kitchen") + Target.devices("d") +
            Target.labels("l") + Target.floors("f") + Target.entities("light.a", "light.b")

        assertEquals(
            Target(listOf("light.a", "light.b"), listOf("kitchen"), listOf("d"), listOf("l"), listOf("f")),
            combined,
        )
    }
}
