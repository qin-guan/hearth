package io.github.qin_guan.hearth.codegen

import com.squareup.kotlinpoet.AnnotationSpec
import com.squareup.kotlinpoet.ClassName
import com.squareup.kotlinpoet.FileSpec
import com.squareup.kotlinpoet.FunSpec
import com.squareup.kotlinpoet.KModifier
import com.squareup.kotlinpoet.ParameterSpec
import com.squareup.kotlinpoet.PropertySpec
import com.squareup.kotlinpoet.TypeName
import com.squareup.kotlinpoet.TypeSpec

/**
 * Beyond this many properties a class no longer compiles (the JVM limits the parameters
 * of the constructor kotlinx.serialization generates).
 */
private const val MAX_ATTRIBUTES = 230

/** `Attributes.kt`: one `@Serializable` data class per group of entities. */
internal fun generateAttributes(packageName: String, groups: List<EntityGroup>): FileSpec {
    val file = generatedFile(packageName, "Attributes")
    for (group in groups) {
        var attributes = group.attributes.entries.sortedBy { it.value.name }
        if (attributes.size > MAX_ATTRIBUTES) {
            System.err.println(
                "hearth-codegen: ${group.attributesClass.simpleName} has ${attributes.size} attributes, " +
                    "keeping $MAX_ATTRIBUTES",
            )
            attributes = attributes.take(MAX_ATTRIBUTES)
        }
        val constructor = FunSpec.constructorBuilder()
        val type = TypeSpec.classBuilder(group.attributesClass)
            .addModifiers(KModifier.DATA)
            .addAnnotation(Types.serializable)
            .addKdoc("Attributes seen on `%L` entities.", group.domain)
        for ((haName, attribute) in attributes) {
            val kotlinType = AttributeType.decode(attribute.type).toTypeName().copy(nullable = true)
            constructor.addParameter(
                ParameterSpec.builder(attribute.name, kotlinType).defaultValue("null").build(),
            )
            val property = PropertySpec.builder(attribute.name, kotlinType).initializer("%N", attribute.name)
            if (haName != attribute.name) {
                property.addAnnotation(
                    AnnotationSpec.builder(Types.serialName).addMember("%S", haName).build(),
                )
            }
            type.addProperty(property.build())
        }
        file.addType(type.primaryConstructor(constructor.build()).build())
    }
    return file.build()
}

private fun AttributeType.toTypeName(): TypeName = when (this) {
    AttributeType.Text -> Types.string

    AttributeType.Integer -> Types.long.copy(
        annotations = listOf(
            AnnotationSpec.builder(Types.serializable).addMember("with = %T::class", Types.roundingLong).build(),
        ),
    )

    AttributeType.Decimal -> Types.double

    AttributeType.Bool -> Types.boolean

    AttributeType.Unknown, AttributeType.Json -> Types.jsonElement

    is AttributeType.ListOf -> Types.listOf(element.toTypeName())
}

/** The entities sharing one entity class and one attribute class. */
internal data class EntityGroup(
    val domain: String,
    val numeric: Boolean,
    val entityClass: ClassName,
    val attributesClass: ClassName,
    val attributes: Map<String, AttributeMetadata>,
    val entities: List<EntitySnapshot>,
)
