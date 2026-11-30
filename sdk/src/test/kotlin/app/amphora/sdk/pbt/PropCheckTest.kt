package app.amphora.sdk.pbt

import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class PropCheckTest {
    @Test
    fun `identical seeds produce byte-identical generated sequences`() {
        val gen = Gen.zip(
            Gen.int(-1000..1000),
            Gen.string("abcdef012345", 0..12),
            Gen.listOf(Gen.boolean(), 0..8),
        )
        val first = mutableListOf<Triple<Int, String, List<Boolean>>>()
        val second = mutableListOf<Triple<Int, String, List<Boolean>>>()

        PropCheck.forAll("replay-1", gen, iterations = 100, seed = 42L) { first += it }
        PropCheck.forAll("replay-2", gen, iterations = 100, seed = 42L) { second += it }

        assertEquals(first, second)
    }

    @Test
    fun `distinct seeds diverge`() {
        val gen = Gen.int(0..1_000_000)
        val a = mutableListOf<Int>()
        val b = mutableListOf<Int>()

        PropCheck.forAll("seed-a", gen, iterations = 32, seed = 1L) { a += it }
        PropCheck.forAll("seed-b", gen, iterations = 32, seed = 2L) { b += it }

        assertNotEquals(a, b)
    }

    @Test
    fun `shrinking reduces a failing integer to the minimal threshold`() {
        val err = assertThrows(AssertionError::class.java) {
            PropCheck.forAll(
                name = "int-below-50",
                gen = Gen.int(0..10_000),
                iterations = 200,
                seed = 12345L,
                shrink = Shrink.int(0),
            ) { n ->
                assertTrue("expected $n < 50", n < 50)
            }
        }
        val msg = err.message.orEmpty()
        assertTrue(msg, "Property failed: int-below-50" in msg)
        assertTrue(msg, "Seed:       12345 (replay with -Damphora.pbt.seed=12345)" in msg)
        assertTrue(msg, "Shrunk:     50" in msg)
    }

    @Test
    fun `shrinking reduces a failing list to the smallest counterexample`() {
        val err = assertThrows(AssertionError::class.java) {
            PropCheck.forAll(
                name = "list-has-no-element-gt-7",
                gen = Gen.listOf(Gen.int(0..100), 1..20),
                iterations = 200,
                seed = 777L,
                shrink = Shrink.list(Shrink.int(0)),
            ) { list ->
                assertTrue("found element > 7 in $list", list.none { it > 7 })
            }
        }
        val msg = err.message.orEmpty()
        assertTrue(msg, "Shrunk:     [8]" in msg)
    }

    @Test
    fun `shrinking reduces a failing map to the single offending entry`() {
        val gen = Gen.mapOf(
            key = Gen.elementOf("a", "b", "c", "d", "e", "f"),
            value = Gen.int(0..50),
            sizeRange = 1..6,
        )
        val err = assertThrows(AssertionError::class.java) {
            PropCheck.forAll(
                name = "map-values-le-10",
                gen = gen,
                iterations = 200,
                seed = 999L,
                shrink = Shrink.map(Shrink.int(0)),
            ) { map ->
                assertTrue("value > 10 in $map", map.values.all { it <= 10 })
            }
        }
        val msg = err.message.orEmpty()
        assertTrue("expected single-entry shrunk map with value 11, got:\n$msg", "=11}" in msg)
        assertTrue(
            "expected single-entry map, got:\n$msg",
            ", " !in msg.substringAfter("Shrunk:").substringBefore("\n"),
        )
    }

    @Test
    fun `weighted generator respects probabilities across samples`() {
        val gen = Gen.weighted(80 to Gen.constant("major"), 20 to Gen.constant("minor"))
        val random = Random(2026L)
        val counts = (1..2000).map { gen.generate(random) }.groupingBy { it }.eachCount()
        val major = counts["major"] ?: 0
        assertTrue("expected ~1600 major hits, got $major", major in 1450..1750)
    }
}
