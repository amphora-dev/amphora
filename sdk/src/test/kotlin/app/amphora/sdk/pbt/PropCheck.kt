package app.amphora.sdk.pbt

import kotlin.random.Random

/**
 * Composable random generator for deterministic property-based testing.
 */
internal fun interface Gen<out T> {
    fun generate(random: Random): T

    fun <R> map(transform: (T) -> R): Gen<R> = Gen { random -> transform(generate(random)) }

    fun <R> flatMap(transform: (T) -> Gen<R>): Gen<R> = Gen { random -> transform(generate(random)).generate(random) }

    companion object {
        fun <T> constant(value: T): Gen<T> = Gen { value }

        fun int(range: IntRange): Gen<Int> {
            require(!range.isEmpty()) { "IntRange must not be empty" }
            return Gen { random ->
                if (range.first == range.last) {
                    range.first
                } else if (range.last == Int.MAX_VALUE) {
                    range.first + random.nextInt(range.last - range.first)
                } else {
                    random.nextInt(range.first, range.last + 1)
                }
            }
        }

        fun long(range: LongRange): Gen<Long> {
            require(!range.isEmpty()) { "LongRange must not be empty" }
            return Gen { random ->
                if (range.first == range.last) {
                    range.first
                } else if (range.last == Long.MAX_VALUE) {
                    range.first + random.nextLong(range.last - range.first)
                } else {
                    random.nextLong(range.first, range.last + 1)
                }
            }
        }

        fun boolean(trueProbability: Double = 0.5): Gen<Boolean> {
            require(trueProbability in 0.0..1.0) { "trueProbability must be in 0.0..1.0" }
            return Gen { random -> random.nextDouble() < trueProbability }
        }

        fun <T> elementOf(items: List<T>): Gen<T> {
            require(items.isNotEmpty()) { "elementOf requires a non-empty list" }
            return Gen { random -> items[random.nextInt(items.size)] }
        }

        fun <T> elementOf(vararg items: T): Gen<T> = elementOf(items.toList())

        fun <T> weighted(vararg choices: Pair<Int, Gen<T>>): Gen<T> {
            require(choices.isNotEmpty()) { "weighted requires at least one choice" }
            val total = choices.sumOf { (w, _) ->
                require(w > 0) { "weights must be positive, got $w" }
                w
            }
            return Gen { random ->
                var pick = random.nextInt(total)
                for ((weight, gen) in choices) {
                    if (pick < weight) return@Gen gen.generate(random)
                    pick -= weight
                }
                choices.last().second.generate(random)
            }
        }

        fun <T> nullable(gen: Gen<T>, nullProbability: Double = 0.25): Gen<T?> {
            require(nullProbability in 0.0..1.0) { "nullProbability must be in 0.0..1.0" }
            return Gen { random -> if (random.nextDouble() < nullProbability) null else gen.generate(random) }
        }

        fun <T> subsetOf(items: Set<T>): Gen<Set<T>> {
            val ordered = items.toList()
            return Gen { random ->
                val out = LinkedHashSet<T>()
                for (item in ordered) {
                    if (random.nextBoolean()) out += item
                }
                out
            }
        }

        fun string(alphabet: String, lengthRange: IntRange): Gen<String> {
            require(alphabet.isNotEmpty()) { "alphabet must not be empty" }
            require(!lengthRange.isEmpty() && lengthRange.first >= 0) { "invalid lengthRange: $lengthRange" }
            val lenGen = int(lengthRange)
            return Gen { random ->
                val len = lenGen.generate(random)
                buildString(len) {
                    repeat(len) { append(alphabet[random.nextInt(alphabet.length)]) }
                }
            }
        }

        fun <T> listOf(element: Gen<T>, sizeRange: IntRange): Gen<List<T>> {
            require(!sizeRange.isEmpty() && sizeRange.first >= 0) { "invalid sizeRange: $sizeRange" }
            val sizeGen = int(sizeRange)
            return Gen { random -> List(sizeGen.generate(random)) { element.generate(random) } }
        }

        fun <K, V> mapOf(key: Gen<K>, value: Gen<V>, sizeRange: IntRange): Gen<Map<K, V>> {
            require(!sizeRange.isEmpty() && sizeRange.first >= 0) { "invalid sizeRange: $sizeRange" }
            val sizeGen = int(sizeRange)
            return Gen { random ->
                val targetSize = sizeGen.generate(random)
                val out = LinkedHashMap<K, V>(targetSize)
                repeat(targetSize) {
                    out[key.generate(random)] = value.generate(random)
                }
                out
            }
        }

        fun <A, B> zip(a: Gen<A>, b: Gen<B>): Gen<Pair<A, B>> = Gen { random ->
            a.generate(random) to b.generate(random)
        }

        fun <A, B, C> zip(a: Gen<A>, b: Gen<B>, c: Gen<C>): Gen<Triple<A, B, C>> =
            Gen { random -> Triple(a.generate(random), b.generate(random), c.generate(random)) }

        fun <A, B, C, D, R> zip(a: Gen<A>, b: Gen<B>, c: Gen<C>, d: Gen<D>, combine: (A, B, C, D) -> R): Gen<R> =
            Gen { random -> combine(a.generate(random), b.generate(random), c.generate(random), d.generate(random)) }
    }
}

/**
 * Shrinks a failing counterexample toward simpler candidates.
 */
internal fun interface Shrink<T> {
    fun shrink(value: T): Sequence<T>

    companion object {
        fun <T> none(): Shrink<T> = Shrink { emptySequence() }

        fun int(target: Int = 0): Shrink<Int> = Shrink { value ->
            sequence {
                if (value == target) return@sequence
                yield(target)
                var step = (value - target) / 2
                while (step != 0) {
                    yield(value - step)
                    step /= 2
                }
                val toward = if (value > target) value - 1 else value + 1
                if (toward != target) yield(toward)
            }.distinct()
        }

        fun string(minLength: Int = 0): Shrink<String> = Shrink { value ->
            sequence {
                if (value.length <= minLength) return@sequence
                if (minLength == 0 && value.isNotEmpty()) yield("")
                val half = value.length / 2
                if (half >= minLength && half < value.length) {
                    yield(value.substring(0, half))
                    yield(value.substring(value.length - half))
                }
                for (i in value.indices) {
                    if (value.length - 1 >= minLength) {
                        yield(value.removeRange(i, i + 1))
                    }
                }
            }.distinct()
        }

        fun <T> list(elementShrink: Shrink<T> = none(), minSize: Int = 0): Shrink<List<T>> = Shrink { value ->
            sequence {
                if (value.size > minSize) {
                    if (minSize == 0 && value.isNotEmpty()) yield(emptyList())
                    val half = value.size / 2
                    if (half >= minSize && half < value.size) {
                        yield(value.subList(0, half))
                        yield(value.subList(value.size - half, value.size))
                    }
                    for (i in value.indices) {
                        if (value.size - 1 >= minSize) {
                            yield(value.filterIndexed { index, _ -> index != i })
                        }
                    }
                }
                for (i in value.indices) {
                    for (shrunk in elementShrink.shrink(value[i])) {
                        yield(value.toMutableList().apply { set(i, shrunk) })
                    }
                }
            }
        }

        fun <K, V> map(valueShrink: Shrink<V> = none()): Shrink<Map<K, V>> = Shrink { value ->
            sequence {
                if (value.isEmpty()) return@sequence
                yield(emptyMap())
                val keys = value.keys.toList()
                if (keys.size > 1) {
                    val half = keys.size / 2
                    yield(value.filterKeys { it in keys.subList(0, half) })
                    yield(value.filterKeys { it in keys.subList(half, keys.size) })
                }
                for (k in keys) {
                    yield(value - k)
                }
                for ((k, v) in value) {
                    for (shrunk in valueShrink.shrink(v)) {
                        yield(value + (k to shrunk))
                    }
                }
            }
        }

        fun <A, B> pair(first: Shrink<A> = none(), second: Shrink<B> = none()): Shrink<Pair<A, B>> = Shrink { (a, b) ->
            sequence {
                for (sa in first.shrink(a)) yield(sa to b)
                for (sb in second.shrink(b)) yield(a to sb)
            }
        }

        fun <A, B, C> triple(
            first: Shrink<A> = none(),
            second: Shrink<B> = none(),
            third: Shrink<C> = none(),
        ): Shrink<Triple<A, B, C>> = Shrink { (a, b, c) ->
            sequence {
                for (sa in first.shrink(a)) yield(Triple(sa, b, c))
                for (sb in second.shrink(b)) yield(Triple(a, sb, c))
                for (sc in third.shrink(c)) yield(Triple(a, b, sc))
            }
        }
    }
}

/**
 * Deterministic, zero-dependency Property-Based Testing harness with greedy shrinking.
 *
 * Replay any failing run with `-Damphora.pbt.seed=<seed>`.
 */
internal object PropCheck {
    const val DEFAULT_ITERATIONS: Int = 250
    const val DEFAULT_SEED: Long = 0xA4F0_2026_1130L
    private const val MAX_SHRINK_STEPS: Int = 64
    private const val MAX_CANDIDATES_PER_STEP: Int = 256
    private const val SEED_MIX: Long = -0x61C8864680B583EBL // 0x9E3779B97F4A7C15

    fun resolveSeed(override: Long? = null): Long =
        override ?: System.getProperty("amphora.pbt.seed")?.toLongOrNull() ?: DEFAULT_SEED

    fun <T> forAll(
        name: String,
        gen: Gen<T>,
        iterations: Int = DEFAULT_ITERATIONS,
        seed: Long = resolveSeed(),
        shrink: Shrink<T> = Shrink.none(),
        property: (T) -> Unit,
    ) {
        require(iterations > 0) { "iterations must be positive" }
        for (iteration in 0 until iterations) {
            val iterRandom = Random(seed + iteration * SEED_MIX)
            val input = gen.generate(iterRandom)
            val failure = runCatchingProperty(input, property) ?: continue

            var smallestInput = input
            var smallestFailure = failure
            var shrinkSteps = 0

            while (shrinkSteps < MAX_SHRINK_STEPS) {
                var improved = false
                var tried = 0
                for (candidate in shrink.shrink(smallestInput)) {
                    if (++tried > MAX_CANDIDATES_PER_STEP) break
                    val candidateFailure = runCatchingProperty(candidate, property)
                    if (candidateFailure != null) {
                        smallestInput = candidate
                        smallestFailure = candidateFailure
                        shrinkSteps++
                        improved = true
                        break
                    }
                }
                if (!improved) break
            }

            val message = buildString {
                appendLine("Property failed: $name")
                appendLine("  Iteration:  ${iteration + 1}/$iterations")
                appendLine("  Seed:       $seed (replay with -Damphora.pbt.seed=$seed)")
                appendLine("  Shrinks:    $shrinkSteps")
                if (shrinkSteps > 0) {
                    appendLine("  Original:   $input")
                    appendLine("  Shrunk:     $smallestInput")
                } else {
                    appendLine("  Input:      $input")
                }
                append("  Failure:    ${smallestFailure::class.simpleName}: ${smallestFailure.message}")
            }
            throw AssertionError(message, smallestFailure)
        }
    }

    private fun <T> runCatchingProperty(input: T, property: (T) -> Unit): Throwable? = try {
        property(input)
        null
    } catch (e: AssertionError) {
        e
    } catch (e: Exception) {
        e
    }
}
