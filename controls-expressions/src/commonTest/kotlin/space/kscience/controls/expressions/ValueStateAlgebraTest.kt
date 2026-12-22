@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package space.kscience.controls.expressions

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import space.kscience.controls.constructor.VirtualValueState
import space.kscience.controls.constructor.ValueState
import space.kscience.controls.time.ValueWithTime
import space.kscience.kmath.expressions.Symbol
import kotlin.math.PI
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/*
 * LLM generated code: Tests for ValueStateAlgebra verifying static expression evaluation,
 * reactive updates on source state changes, and flow subscription notifications.
 */
class ValueStateAlgebraTest {

    @Test
    fun testStaticComputation() {
        val x = ValueState(PI / 6)
        val y = ValueState(2.0)
        val bindings = mapOf(
            Symbol("x") to x,
            Symbol("y") to y
        )

        assertEquals(0.0, ValueStateAlgebra.interpret("0.0", bindings).value)

        // Arithmetic, brackets, and trigonometry: sin(x) * y + (4.0 / 2.0) - cos(0.0)
        // sin(PI/6) = 0.5; 0.5 * 2.0 = 1.0; 1.0 + (4.0 / 2.0) = 3.0; 3.0 - 1.0 = 2.0
        val expr = ValueStateAlgebra.interpret("sin(x) * y + (4.0 / 2.0) - cos(0.0)", bindings)
        assertEquals(2.0, expr.value!!, 1e-9)

        // Complex arithmetic with brackets and powers
        // ((2.0 + 3.0) * (10.0 - 4.0)) / (1.0 + 2.0) = (5.0 * 6.0) / 3.0 = 10.0
        val arithmeticExpr = ValueStateAlgebra.interpret("((2.0 + 3.0) * (10.0 - 4.0)) / (1.0 + 2.0)", emptyMap())
        assertEquals(10.0, arithmeticExpr.value!!, 1e-9)

        // Trigonometric identities and functions: atan(1.0) * 4.0 == PI, sin(PI/2) == 1.0, cos(PI) == -1.0
        val piState = ValueState(PI)
        val trigExpr =
            ValueStateAlgebra.interpret("sin(pi / 2.0) + cos(pi) + atan(1.0) * 4.0", mapOf(Symbol("pi") to piState))
        assertEquals(PI, trigExpr.value!!, 1e-9)
    }

    @Test
    fun testValueChangeWhenInitialValueChanges() {
        val a = VirtualValueState(2.0)
        val b = VirtualValueState(3.0)
        val bindings = mapOf(
            Symbol("a") to a,
            Symbol("b") to b
        )

        // a * a + 2.0 * a * b + b * b = (a + b)^2
        val expr = ValueStateAlgebra.interpret("a * a + 2.0 * a * b + b * b", bindings)

        // Initial: (2 + 3)^2 = 25
        assertEquals(25.0, expr.value!!, 1e-9)

        // Change 'a' to 4.0: (4 + 3)^2 = 49
        a.value = 4.0
        assertEquals(49.0, expr.value!!, 1e-9)

        // Change 'b' to 1.0: (4 + 1)^2 = 25
        b.value = 1.0
        assertEquals(25.0, expr.value!!, 1e-9)

        // Change both: a = 1.5, b = 2.5: (1.5 + 2.5)^2 = 16
        a.value = 1.5
        b.value = 2.5
        assertEquals(16.0, expr.value!!, 1e-9)
    }

    @Test
    fun testSubscriptionSendsNewValueWhenSourceChanges() = runTest {
        val x = VirtualValueState(2.0)
        val y = VirtualValueState(5.0)
        val bindings = mapOf(
            Symbol("x") to x,
            Symbol("y") to y
        )

        val expr = ValueStateAlgebra.interpret("x * 10.0 + y", bindings)

        val channel = Channel<Double?>(Channel.UNLIMITED)
        val job = launch {
            expr.subscribe().collect {
                channel.send(it)
            }
        }

        // Initial emissions from merged source states
        val initialValue = channel.receive()
        assertEquals(25.0, initialValue!!, 1e-9)

        // If both sources emitted initial values during merge, drain any duplicate initial values
        while (!channel.isEmpty) {
            val drain = channel.receive()
            assertEquals(25.0, drain!!, 1e-9)
        }

        // Change source x
        x.value = 3.0
        assertEquals(35.0, channel.receive()!!, 1e-9)

        // Change source y
        y.value = 8.0
        assertEquals(38.0, channel.receive()!!, 1e-9)

        // Change source x again via emit
        x.emit(1.0)
        assertEquals(18.0, channel.receive()!!, 1e-9)

        job.cancel()
    }

    @Test
    fun testSubscriptionWithTime() = runTest {
        val x = VirtualValueState(1.0)
        val bindings = mapOf(Symbol("x") to x)

        val expr = ValueStateAlgebra.interpret("sin(x)", bindings)

        val channel = Channel<ValueWithTime<Double?>>(Channel.UNLIMITED)
        val job = launch {
            expr.subscribeWithTime().collect {
                channel.send(it)
            }
        }

        val first = channel.receive()
        assertEquals(sin(1.0), first.value!!, 1e-9)

        // Advance slightly and update
        delay(10.milliseconds)
        x.value = PI / 2
        val second = channel.receive()
        assertEquals(1.0, second.value!!, 1e-9)
        assertTrue(second.time >= first.time)

        job.cancel()
    }

    @Test
    fun testConstNullAndEmptyArgs() = runTest {
        val algebra = ValueStateAlgebra()
        val nullConst = algebra.const(null)
        assertNull(nullConst.value)
        assertEquals(ValueWithTime<Double?>(null, Instant.DISTANT_PAST), nullConst.subscribeWithTime().first())

        val two = algebra.const(2.0)
        assertEquals(ValueWithTime<Double?>(2.0, Instant.DISTANT_PAST), two.valueWithTime)
        assertEquals(ValueWithTime<Double?>(2.0, Instant.DISTANT_PAST), two.subscribeWithTime().first())
    }

    @Test
    fun testValueWithTimeReadsEachDependencyOnce() {
        val t0 = Instant.fromEpochSeconds(1_000)
        var reads = 0
        val source = object : ValueState<Double?> {
            override val valueWithTime
                get() = if (reads++ == 0) ValueWithTime(2.0, t0) else ValueWithTime(9.0, t0 + 1.seconds)
            override fun subscribeWithTime() = flowOf(valueWithTime)
            override fun toString() = "CountingState"
        }
        val state = ValueStateAlgebra().run { add(source, const(1.0)) }
        assertEquals(ValueWithTime(3.0, t0), state.valueWithTime)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun testSubscribeWithTimeCombinesTimestampsAndNulls() = runTest {
        val t0 = Instant.fromEpochSeconds(1_000)
        val samples = MutableStateFlow(ValueWithTime<Double?>(2.0, t0))
        val source = object : ValueState<Double?> {
            override val valueWithTime get() = samples.value
            override fun subscribeWithTime() = samples
            override fun toString() = "SharedState"
        }
        val state = ValueStateAlgebra().run { add(add(source, const(1.0)), scale(source, 2.0)) }
        val received = mutableListOf<ValueWithTime<Double?>>()
        backgroundScope.launch { state.subscribeWithTime().collect { received.add(it) } }
        runCurrent()
        assertEquals(ValueWithTime(7.0, t0), received.last())

        samples.value = ValueWithTime(null, t0 + 1.seconds)
        runCurrent()
        assertEquals(ValueWithTime<Double?>(null, t0 + 1.seconds), received.last())

        samples.value = ValueWithTime(2.0, t0 + 2.seconds)
        runCurrent()
        assertEquals(ValueWithTime(7.0, t0 + 2.seconds), received.last())
    }

    @Test
    fun testDistinctDependenciesWithSameHashCode() {
        class EqualState(var v: Double) : ValueState<Double?> {
            override val valueWithTime get() = ValueWithTime<Double?>(v, Instant.DISTANT_PAST)
            override fun subscribeWithTime() = flowOf(valueWithTime)
            override fun equals(other: Any?): Boolean = other is EqualState
            override fun hashCode(): Int = 7
            override fun toString() = "EqualState($v)"
        }
        val a = EqualState(1.0)
        val b = EqualState(2.0)
        val left = ValueStateAlgebra().run { add(a, const(3.0)) }
        val right = ValueStateAlgebra().run { add(b, const(4.0)) }
        val sum = ValueStateAlgebra().add(left, right)
        assertEquals(10.0, sum.value)
        assertEquals(0.5, ValueStateAlgebra().divide(a, b).value)
        assertEquals(4.0 / 6.0, ValueStateAlgebra().divide(left, right).value)
        a.v = 11.0
        b.v = 22.0
        assertEquals(40.0, sum.value)
    }
}
