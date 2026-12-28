package io.github.qin_guan.hearth.codegen

import com.squareup.kotlinpoet.AnnotationSpec
import com.squareup.kotlinpoet.ClassName
import com.squareup.kotlinpoet.CodeBlock
import com.squareup.kotlinpoet.FileSpec
import com.squareup.kotlinpoet.FunSpec
import com.squareup.kotlinpoet.KModifier
import com.squareup.kotlinpoet.ParameterizedTypeName.Companion.parameterizedBy
import com.squareup.kotlinpoet.PropertySpec
import com.squareup.kotlinpoet.TypeSpec

/** Domains whose state is `on` or `off`. */
private val ON_OFF_DOMAINS = setOf(
    "automation", "binary_sensor", "fan", "humidifier", "input_boolean", "light", "remote", "script", "siren",
    "switch",
)

/** Members of the entity base classes, which service functions must not shadow. */
private val ENTITY_MEMBERS = listOf(
    "attribute", "attributes", "attributesOf", "callService", "callServiceForResponse", "client", "domain",
    "entityId", "friendlyName", "isOn", "state", "stateChanges", "stateChangesWithCurrent", "stateFlow",
    "stateValueChanges", "stateValueChangesWithCurrent", "unitOfMeasurement", "value",
)

/** A service function as offered on one entity class, under [name]. */
private data class EntityFunction(val name: String, val function: ServiceFunction)

/**
 * `Entities.kt`: entity classes with their service methods, the same methods on lists of
 * entities, one accessor class per domain and the root `Entities(hearth)`.
 */
internal fun generateEntities(
    packageName: String,
    groups: List<EntityGroup>,
    functions: Map<String, List<ServiceFunction>>,
): FileSpec {
    val file = generatedFile(packageName, "Entities")
    for (group in groups) {
        val entityFunctions = entityFunctions(group.domain, functions)
        file.addType(entityClass(packageName, group, entityFunctions))
        entityFunctions.forEach { file.addFunction(listFunction(packageName, group, it)) }
    }

    val root = TypeSpec.classBuilder("Entities")
        .addKdoc("Every entity of the instance, by domain.")
        .primaryConstructor(FunSpec.constructorBuilder().addParameter("hearth", Types.hearth).build())
    val rootNames = Names()
    for ((domain, domainGroups) in groups.groupBy { it.domain }) {
        val accessor = ClassName(packageName, domain.toPascalCase() + "Entities")
        file.addType(accessorClass(accessor, domainGroups))
        root.addProperty(
            PropertySpec.builder(rootNames.claim(domain.toCamelCase()), accessor)
                .initializer("%T(hearth)", accessor)
                .build(),
        )
    }
    file.addType(root.build())
    return file.build()
}

/** Own-domain services keep their names; a clashing service of another domain is prefixed with it. */
private fun entityFunctions(domain: String, functions: Map<String, List<ServiceFunction>>): List<EntityFunction> {
    val names = Names(ENTITY_MEMBERS)
    val own = functions[domain].orEmpty().filter { it.service.appliesTo(domain) }
    val ownNames = own.map { EntityFunction(names.claim(it.name), it) }
    val others = functions.filterKeys { it != domain }.values.flatten().filter { it.service.appliesTo(domain) }
    val taken = ownNames.mapTo(HashSet()) { it.name }
    return ownNames + others.map { function ->
        val preferred = if (function.name in taken || function.name in ENTITY_MEMBERS) {
            "${function.service.domain}_${function.name}".toCamelCase()
        } else {
            function.name
        }
        EntityFunction(names.claim(preferred), function).also { taken += it.name }
    }
}

private fun entityClass(packageName: String, group: EntityGroup, functions: List<EntityFunction>): TypeSpec {
    val base = if (group.numeric) Types.typedNumericEntity else Types.typedEntity
    val type = TypeSpec.classBuilder(group.entityClass)
        .addKdoc("A %L`%L` entity.", if (group.numeric) "numeric " else "", group.domain)
        .primaryConstructor(
            FunSpec.constructorBuilder()
                .addParameter("entityId", Types.string)
                .addParameter("hearth", Types.hearth)
                .build(),
        )
        .superclass(base.parameterizedBy(group.attributesClass))
        .addSuperclassConstructorParameter("entityId")
        .addSuperclassConstructorParameter("hearth")
        .addSuperclassConstructorParameter("%T.serializer()", group.attributesClass)
    if (functions.isNotEmpty()) {
        type.addProperty(
            PropertySpec.builder("client", Types.hearth, KModifier.INTERNAL).initializer("hearth").build(),
        )
    }
    if (group.domain in ON_OFF_DOMAINS) {
        type.addProperty(
            PropertySpec.builder("isOn", Types.boolean)
                .addKdoc("Whether the state is `on`.")
                .getter(FunSpec.getterBuilder().addStatement("return state.%M", Types.isOn).build())
                .build(),
        )
    }
    for ((name, function) in functions) {
        val method = signature(name, function)
        method.addStatement(
            "%L%T(client).%N(%L)",
            if (function.returnsResponse) "return " else "",
            servicesClass(packageName, function.service.domain),
            function.name,
            arguments(function, CodeBlock.of("%T.entities(entityId)", Types.target)),
        )
        type.addFunction(method.build())
    }
    return type.build()
}

/** The same service on several entities, as one call targeting all of them. */
private fun listFunction(packageName: String, group: EntityGroup, entry: EntityFunction): FunSpec {
    val (name, function) = entry
    val method = signature(name, function)
        .receiver(ClassName("kotlin.collections", "Iterable").parameterizedBy(group.entityClass))
        .addAnnotation(
            AnnotationSpec.builder(JvmName::class)
                .addMember("%S", name + group.entityClass.simpleName)
                .build(),
        )
    if (function.returnsResponse) {
        method.addStatement("val first = firstOrNull() ?: return %T", Types.jsonNull)
    } else {
        method.addStatement("val first = firstOrNull() ?: return")
    }
    method.addStatement(
        "val entities = %T(entityIds = map { it.entityId }.distinct())",
        Types.target,
    )
    method.addStatement(
        "%L%T(first.client).%N(%L)",
        if (function.returnsResponse) "return " else "",
        servicesClass(packageName, function.service.domain),
        function.name,
        arguments(function, CodeBlock.of("entities")),
    )
    return method.build()
}

private fun signature(name: String, function: ServiceFunction): FunSpec.Builder {
    val builder = FunSpec.builder(name)
        .addModifiers(KModifier.SUSPEND)
        .addKdoc("%L", function.kdoc())
    function.parameters.forEach { builder.addParameter(it.spec()) }
    if (function.returnsResponse) builder.returns(Types.jsonElement)
    return builder
}

private fun arguments(function: ServiceFunction, target: CodeBlock): CodeBlock {
    val arguments = listOf(CodeBlock.of("target = %L", target)) +
        function.parameters.map { CodeBlock.of("%N = %N", it.name, it.name) }
    return CodeBlock.builder().add(arguments.joinToString(",♢") { "%L" }, *arguments.toTypedArray()).build()
}

private fun accessorClass(className: ClassName, groups: List<EntityGroup>): TypeSpec {
    val type = TypeSpec.classBuilder(className)
        .addKdoc("The `%L` entities.", groups.first().domain)
        .primaryConstructor(FunSpec.constructorBuilder().addParameter("hearth", Types.hearth).build())
        .addProperty(PropertySpec.builder("hearth", Types.hearth, KModifier.PRIVATE).initializer("hearth").build())
    val names = Names(listOf("all", "numeric", "text", "hearth"))
    val properties = mutableMapOf<EntityGroup, MutableList<String>>()
    val entities = groups.flatMap { group -> group.entities.map { group to it } }.sortedBy { it.second.entityId }
    for ((group, entity) in entities) {
        val name = names.claim(entity.entityId.substringAfter('.').toCamelCase(fallback = "entity"))
        properties.getOrPut(group, ::mutableListOf) += name
        val property = PropertySpec.builder(name, group.entityClass)
            .getter(FunSpec.getterBuilder().addStatement("return %T(%S, hearth)", group.entityClass, entity.entityId).build())
        property.addKdoc("%L", (entity.attributes.string("friendly_name") ?: entity.entityId).asKdoc())
        type.addProperty(property.build())
    }

    fun list(name: String, elementType: ClassName, members: List<String>, kdoc: String) {
        val value = CodeBlock.builder().add("return listOf(")
        members.forEachIndexed { index, member -> value.add(if (index == 0) "%N" else ",♢%N", member) }
        value.add(")\n")
        type.addProperty(
            PropertySpec.builder(name, Types.listOf(elementType))
                .addKdoc("%L", kdoc)
                .getter(FunSpec.getterBuilder().addCode(value.build()).build())
                .build(),
        )
    }

    val single = groups.singleOrNull()
    if (single != null) {
        list("all", single.entityClass, properties.getValue(single), "All of them.")
    } else {
        for (group in groups) {
            val name = if (group.numeric) "numeric" else "text"
            list(name, group.entityClass, properties.getValue(group), "Those with ${if (group.numeric) "a numeric" else "a text"} state.")
        }
        type.addProperty(
            PropertySpec.builder("all", Types.listOf(Types.entity))
                .addKdoc("All of them.")
                .getter(FunSpec.getterBuilder().addStatement("return text + numeric").build())
                .build(),
        )
    }
    return type.build()
}
