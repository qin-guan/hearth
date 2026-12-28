package io.github.qin_guan.hearth.codegen

import com.squareup.kotlinpoet.ClassName
import com.squareup.kotlinpoet.CodeBlock
import com.squareup.kotlinpoet.FileSpec
import com.squareup.kotlinpoet.FunSpec
import com.squareup.kotlinpoet.KModifier
import com.squareup.kotlinpoet.ParameterSpec
import com.squareup.kotlinpoet.PropertySpec
import com.squareup.kotlinpoet.TypeName
import com.squareup.kotlinpoet.TypeSpec

private val JAVA_DATE = ClassName("java.time", "LocalDate")
private val JAVA_TIME = ClassName("java.time", "LocalTime")
private val JAVA_DATE_TIME = ClassName("java.time", "LocalDateTime")

/** A function parameter standing for a service field. */
internal data class Parameter(val name: String, val field: Field) {
    val type: TypeName
        get() {
            val single = when (this.field.kind) {
                ValueKind.Text -> Types.string
                ValueKind.Integer -> Types.long
                ValueKind.Decimal -> Types.double
                ValueKind.Bool -> Types.boolean
                ValueKind.Date -> JAVA_DATE
                ValueKind.Time -> JAVA_TIME
                ValueKind.DateTime -> JAVA_DATE_TIME
                ValueKind.RgbColor -> Types.listOf(Types.int)
                ValueKind.Json -> Types.jsonElement
            }
            val type = if (this.field.multiple) Types.listOf(single) else single
            return type.copy(nullable = !this.field.required)
        }

    fun spec(): ParameterSpec = ParameterSpec.builder(name, type)
        .apply { if (!field.required) defaultValue("null") }
        .build()
}

/** A function to be generated for a service, shared by the service and entity classes. */
internal data class ServiceFunction(
    val service: Service,
    val name: String,
    val parameters: List<Parameter>,
    val returnsResponse: Boolean,
) {
    fun kdoc(): String = buildString {
        append(service.description?.takeIf { it.isNotBlank() } ?: "Calls `${service.domain}.${service.name}`.")
        if (returnsResponse) append("\n\nReturns the service's response.")
        val documented = parameters.filter { it.field.documentation != null }
        if (documented.isNotEmpty()) append("\n")
        documented.forEach { append("\n@param ${it.name} ${it.field.documentation}") }
    }.asKdoc()
}

/**
 * The functions of one service: one, or two when the response is optional. Required
 * fields come first. [functionNames] keeps them unique within the service class.
 */
internal fun serviceFunctions(service: Service, functionNames: Names): List<ServiceFunction> {
    // Names that the generated bodies use themselves, which a parameter would shadow.
    val reserved = if (service.takesTarget) listOf("target", "client", "entityId", "first", "entities") else emptyList()
    val parameterNames = Names(reserved)
    val parameters = service.fields
        .sortedByDescending { it.required }
        .map { field ->
            val preferred = field.name.toCamelCase()
            val name = if (preferred in reserved) "${preferred}Field" else preferred
            Parameter(parameterNames.claim(name), field)
        }
    val name = service.name.toCamelCase()
    fun function(preferred: String, returnsResponse: Boolean) =
        ServiceFunction(service, functionNames.claim(preferred), parameters, returnsResponse)
    return when (service.response) {
        Response.None -> listOf(function(name, false))
        Response.Only -> listOf(function(name, true))
        Response.Optional -> listOf(function(name, false), function("${name}WithResponse", true))
    }
}

/** `Services.kt`: a class per service domain and the root `Services(hearth)`. */
internal fun generateServices(
    packageName: String,
    functions: Map<String, List<ServiceFunction>>,
): FileSpec {
    val file = generatedFile(packageName, "Services")
    val root = TypeSpec.classBuilder("Services")
        .addKdoc("Every service of the instance, by domain.")
        .primaryConstructor(hearthConstructor())
    val rootNames = Names()
    for ((domain, domainFunctions) in functions) {
        val className = servicesClass(packageName, domain)
        val type = TypeSpec.classBuilder(className)
            .addKdoc("The `%L` services.", domain)
            .primaryConstructor(hearthConstructor())
            .addProperty(PropertySpec.builder("hearth", Types.hearth, KModifier.PRIVATE).initializer("hearth").build())
        domainFunctions.forEach { type.addFunction(serviceMethod(it)) }
        file.addType(type.build())
        root.addProperty(
            PropertySpec.builder(rootNames.claim(domain.toCamelCase()), className)
                .initializer("%T(hearth)", className)
                .build(),
        )
    }
    file.addType(root.build())
    return file.build()
}

internal fun servicesClass(packageName: String, domain: String): ClassName =
    ClassName(packageName, domain.toPascalCase() + "Services")

private fun hearthConstructor(): FunSpec = FunSpec.constructorBuilder().addParameter("hearth", Types.hearth).build()

private fun serviceMethod(function: ServiceFunction): FunSpec {
    val service = function.service
    val builder = FunSpec.builder(function.name)
        .addModifiers(KModifier.SUSPEND)
        .addKdoc("%L", function.kdoc())
    if (service.takesTarget) builder.addParameter("target", Types.target)
    function.parameters.forEach { builder.addParameter(it.spec()) }

    val body = CodeBlock.builder()
    val data = Names(function.parameters.map { it.name } + "target").claim("serviceData")
    if (function.parameters.isNotEmpty()) {
        body.beginControlFlow("val %N = %M", data, Types.buildJsonObject)
        function.parameters.forEach { body.add(putStatement(it)) }
        body.endControlFlow()
    }

    val arguments = buildList {
        add(CodeBlock.of("%S", service.domain))
        add(CodeBlock.of("%S", service.name))
        if (function.parameters.isNotEmpty()) add(CodeBlock.of("data = %N", data))
        if (service.takesTarget) add(CodeBlock.of("target = target"))
    }.joinToString(", ")
    if (function.returnsResponse) {
        builder.returns(Types.jsonElement)
        body.addStatement("return this.hearth.callServiceForResponse(%L)", arguments)
    } else {
        body.addStatement("this.hearth.callService(%L)", arguments)
    }
    return builder.addCode(body.build()).build()
}

/** Puts one parameter into the service data, unless it is an omitted optional one. */
private fun putStatement(parameter: Parameter): CodeBlock {
    val (name, field) = parameter
    val value = CodeBlock.of("%N", name)
    val encoded = if (field.multiple) {
        CodeBlock.of("%T(%L.map { %L })", Types.jsonArray, value, element(field.kind, CodeBlock.of("it")))
    } else {
        when (field.kind) {
            ValueKind.RgbColor -> element(field.kind, value)
            ValueKind.Date, ValueKind.Time, ValueKind.DateTime -> formatted(field.kind, value)
            else -> value
        }
    }
    val statement = CodeBlock.of("%M(%S, %L)", Types.put, field.name, encoded)
    return if (field.required) {
        CodeBlock.builder().addStatement("%L", statement).build()
    } else {
        CodeBlock.builder().addStatement("if (%N != null) %L", name, statement).build()
    }
}

private fun element(kind: ValueKind, value: CodeBlock): CodeBlock = when (kind) {
    ValueKind.Json -> value
    ValueKind.RgbColor -> CodeBlock.of("%T(%L.map { c -> %T(c) })", Types.jsonArray, value, Types.jsonPrimitive)
    ValueKind.Date, ValueKind.Time, ValueKind.DateTime ->
        CodeBlock.of("%T(%L)", Types.jsonPrimitive, formatted(kind, value))

    else -> CodeBlock.of("%T(%L)", Types.jsonPrimitive, value)
}

/** The text formats Home Assistant's validators expect. */
private fun formatted(kind: ValueKind, value: CodeBlock): CodeBlock = when (kind) {
    ValueKind.Date -> CodeBlock.of("%T.ISO_LOCAL_DATE.format(%L)", Types.dateTimeFormatter, value)
    ValueKind.Time -> CodeBlock.of("%T.ISO_LOCAL_TIME.format(%L)", Types.dateTimeFormatter, value)
    else -> CodeBlock.of("%T.ofPattern(%S).format(%L)", Types.dateTimeFormatter, "yyyy-MM-dd HH:mm:ss", value)
}
