package ru.vpa.porting.verification

import java.net.URLClassLoader
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test

class DaikonTraceTest {
    @Test
    fun `preserve values and split observations without feeding the label to Daikon`() {
        val values =
            mapOf(
                "number" to Long.MAX_VALUE,
                "flag" to false,
                "data[..]" to intArrayOf(-128, 0, 127),
                "text" to "a\"\n\\b\ud800",
                "unavailable" to null,
            )
        val rows =
            listOf(
                Observation(true, values),
                Observation(false, values + ("data[..]" to intArrayOf())),
            )
        val directory = Files.createTempDirectory("daikon-trace")
        val files =
            DaikonTrace(
                    "foreign.function",
                    mapOf(
                        "number" to "long",
                        "flag" to "boolean",
                        "data[..]" to "int[]",
                        "text" to "java.lang.String",
                        "unavailable" to "int",
                    ),
                    rows,
                )
                .write(directory)
        assertEquals(rows, DaikonTrace.read(directory))
        val differences = Files.readAllLines(directory.resolve("differences.jsonl"))
        assertEquals(listOf(DaikonTrace.jsonText(rows[1])), differences)
        val saved = DaikonTrace.read(directory)[0].values
        assertEquals(null, saved["unavailable"])
        assertEquals("a\"\n\\b\ud800", saved["text"])
        val matches = Files.readString(files[0])
        val mismatches = Files.readString(files[1])
        assertTrue(matches.contains("number\n9223372036854775807\n1"))
        assertTrue(matches.contains("flag\n0\n1"))
        assertTrue(matches.contains("data[..]\n[-128 0 127]\n1"))
        assertTrue(matches.contains("unavailable\nnonsensical\n2"))
        assertTrue(mismatches.contains("data[..]\n[]\n1"))
        assertTrue(!matches.contains("variable matches"))
    }

    @Test
    fun `reject missing fields and fractional integers rather than losing data`() {
        assertFailsWith<IllegalArgumentException> {
            DaikonTrace("example", mapOf("x" to "int"), listOf(Observation(true, emptyMap())))
        }
        assertFailsWith<ArithmeticException> {
            DaikonTrace(
                    "example",
                    mapOf("x" to "int"),
                    listOf(
                        Observation(
                            true,
                            mapOf("x" to 1.5),
                        )
                    ),
                )
                .write(Files.createTempDirectory("daikon-invalid"))
        }
    }

    @Test
    fun `native API exports every observed invariant and inventories every registered type`() {
        val jar = Path.of(requireNotNull(System.getProperty("daikonJar")))
        val directory = Files.createTempDirectory("native-daikon")
        val rows =
            (0 until 60).map { i ->
                Observation(
                    false,
                    mapOf(
                        "x" to -(i % 10 + 1),
                        "y" to i % 10 + 20,
                        "flag" to true,
                        "text" to listOf("one\ud800", "two\n\"", "three")[i % 3],
                        "items[..]" to intArrayOf(i, i + 1),
                    ),
                )
            }
        val columns =
            mapOf(
                "x" to "int",
                "y" to "int",
                "flag" to "boolean",
                "text" to "java.lang.String",
                "items[..]" to "int[]",
            )
        runDaikon(jar, DaikonTrace("native.example", columns, rows).write(directory), directory)
        val predicates = DaikonTrace.readPredicates(directory)
        assertTrue(predicates.all { it.condition != null || it.todo?.startsWith("TODO:") == true })
        assertTrue(
            predicates.any { it.condition?.variable == "text" && it.condition.operator == "in" }
        )
        assertTrue(predicates.any { it.condition == null && it.kind.contains("sequence") })
        for (predicate in predicates) {
            val condition = predicate.condition ?: continue
            if (
                condition.variable in columns &&
                    (condition.otherVariable == null || condition.otherVariable in columns)
            )
                assertTrue(rows.all { condition.test(it.values) == true }, predicate.display)
        }
        val support =
            DaikonTrace.readJson(
                Files.readString(directory.resolve("predicate-support.json")),
                Array<PredicateSupport>::class.java,
            )
        assertTrue(support.size > 100)
        assertTrue(support.all { it.status == "supported" || it.todo?.startsWith("TODO:") == true })
        URLClassLoader(
                arrayOf(directory.resolve("daikon-api").toUri().toURL(), jar.toUri().toURL()),
                ClassLoader.getPlatformClassLoader(),
            )
            .use { loader ->
                val daikon = loader.loadClass("daikon.Daikon")
                daikon.getMethod("setup_proto_invs").invoke(null)
                val prototypes = daikon.getField("proto_invs").get(null) as List<*>
                val catalog = support.map { it.kind }.toSet()
                assertTrue(prototypes.all { it!!.javaClass.name in catalog })
                val explicitCatalog =
                    loader.loadClass("ru.vpa.porting.verification.DaikonPredicateCatalog")
                val kinds =
                    explicitCatalog
                        .getDeclaredMethod("knownKinds")
                        .apply { isAccessible = true }
                        .invoke(null) as Set<*>
                assertEquals(
                    expected = catalog,
                    actual = kinds,
                    message =
                        "Every concrete class in the supplied Daikon jar must have an explicit catalog entry",
                )
                assertEquals(expected = 21, actual = support.count { it.status == "supported" })
                val invariantType = loader.loadClass("daikon.inv.Invariant")
                val sliceType = loader.loadClass("daikon.PptSlice")
                val convert =
                    explicitCatalog.getDeclaredMethod("convert", invariantType).apply {
                        isAccessible = true
                    }
                val points =
                    loader
                        .loadClass("daikon.FileIO")
                        .getMethod(
                            "read_serialized_pptmap",
                            java.io.File::class.java,
                            Boolean::class.javaPrimitiveType,
                        )
                        .invoke(null, directory.resolve("result.inv.gz").toFile(), true)
                val allPoints =
                    points.javaClass.getMethod("ppt_all_iterable").invoke(points) as Iterable<*>
                val instances = allPoints.flatMap { point ->
                    point!!.javaClass.getMethod("invariants_vector").invoke(point) as List<*>
                }
                fun slice(name: String): Any =
                    instances
                        .map { invariantType.getField("ppt").get(it) }
                        .first { slice ->
                            val variables = sliceType.getField("var_infos").get(slice) as Array<*>
                            variables.size == 1 &&
                                variables.single()!!.let {
                                    it.javaClass.getMethod("name").invoke(it)
                                } == name
                        }
                fun condition(kind: String, name: String): Pair<Any, Condition> {
                    val type = loader.loadClass("daikon.inv.unary.scalar.$kind")
                    val instance =
                        type
                            .getMethod("instantiate_dyn", sliceType)
                            .invoke(type.getMethod("get_proto").invoke(null), slice(name))
                    val converted = requireNotNull(convert.invoke(null, instance))
                    fun field(name: String) =
                        converted.javaClass
                            .getDeclaredMethod(name)
                            .apply { isAccessible = true }
                            .invoke(converted)
                    return instance to
                        Condition(
                            variable = field("variable") as String,
                            operator = field("operator") as String,
                            constant = field("constant"),
                        )
                }
                for (kind in
                    listOf(
                        "Positive",
                        "RangeInt\$BooleanVal",
                        "RangeInt\$Bound0_63",
                        "RangeInt\$EqualMinusOne",
                        "RangeInt\$EqualOne",
                        "RangeInt\$EqualZero",
                        "RangeInt\$GreaterEqual64",
                        "RangeInt\$GreaterEqualZero",
                    )) {
                    val (instance, condition) = condition(kind = kind, name = "x")
                    for (value in listOf(Long.MIN_VALUE, -1L, 0L, 1L, 63L, 64L, Long.MAX_VALUE)) {
                        val native =
                            instance.javaClass
                                .getMethod(
                                    "check_modified",
                                    Long::class.javaPrimitiveType,
                                    Int::class.javaPrimitiveType,
                                )
                                .invoke(instance, value, 1) !=
                                loader
                                    .loadClass("daikon.inv.InvariantStatus")
                                    .getField("FALSIFIED")
                                    .get(null)
                        assertEquals(
                            native,
                            condition.test(values = mapOf("x" to value)),
                            "$kind: $value",
                        )
                    }
                }
                val (_, booleanNonZero) = condition(kind = "NonZero", name = "flag")
                assertEquals(true, booleanNonZero.test(values = mapOf("flag" to true)))
                assertEquals(false, booleanNonZero.test(values = mapOf("flag" to false)))
                val reason =
                    explicitCatalog
                        .getDeclaredMethod("todo", String::class.java)
                        .apply { isAccessible = true }
                        .invoke(null, "daikon.inv.future.NewInvariant") as String
                assertTrue(reason.startsWith("TODO: uncatalogued Daikon invariant class:"))
            }
    }
}
