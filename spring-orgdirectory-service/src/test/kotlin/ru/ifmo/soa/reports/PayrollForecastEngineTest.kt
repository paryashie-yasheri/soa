package ru.ifmo.soa.reports

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import ru.ifmo.soa.core.DirectoryPayrollSnapshot

class PayrollForecastEngineTest {
    private val engine = PayrollForecastEngine()
    private val source = DirectoryPayrollSnapshot(
        revision = 12,
        organizationCount = 3,
        employeeCount = 15,
        employeesWithSalary = 12,
        employeesWithoutSalary = 2,
        employeesWithInvalidSalary = 1,
        monthlyPayrollRub = 1_250_000.0,
    )

    @Test
    fun `same seed and source produce deterministic forecast`() {
        val request = PayrollForecastRequest(12, 1000, 5.0, 15.0, 67322)
        assertEquals(engine.forecast(source, request), engine.forecast(source, request))
    }

    @Test
    fun `zero volatility creates ordered stable quantiles and includes every month`() {
        val request = PayrollForecastRequest(36, 100, 0.0, 0.0, 1)
        val result = engine.forecast(source, request)
        assertEquals((1..36).toList(), result.points.map { it.month })
        result.points.forEach { point ->
            assertEquals(point.meanRub, point.p05Rub)
            assertEquals(point.p05Rub, point.medianRub)
            assertEquals(point.medianRub, point.p95Rub)
        }
        assertTrue(result.disclaimer.contains("not a statistically trained forecast"))
    }

    @Test
    fun `percentiles stay ordered and the scenario starts from monthly payroll`() {
        val result = engine.forecast(source, PayrollForecastRequest(2, 2000, 8.0, 40.0, 42))
        assertEquals(2, result.points.size)
        result.points.forEach { point ->
            assertTrue(point.p05Rub <= point.medianRub)
            assertTrue(point.medianRub <= point.p95Rub)
            assertTrue(point.meanRub >= 0.0)
        }
        assertTrue(result.points.first().p95Rub > source.monthlyPayrollRub)
    }

    @Test
    fun `zero payroll remains zero and csv is valid utf8 with one row per month`() {
        val emptyPayroll = source.copy(monthlyPayrollRub = 0.0)
        val result = engine.forecast(emptyPayroll, PayrollForecastRequest(2, 100, 25.0, 80.0, 4))
        assertTrue(result.points.all { it.meanRub == 0.0 && it.p95Rub == 0.0 })
        assertEquals(4, engine.csv(result).toString(Charsets.UTF_8).lines().filter(String::isNotBlank).size)
    }

    @Test
    fun `total annual contraction can reduce a payroll scenario to zero`() {
        val result = engine.forecast(source, PayrollForecastRequest(2, 100, -100.0, 0.0, 7))
        assertEquals(0.0, result.points.first().meanRub)
        assertEquals(0.0, result.points.last().meanRub)
    }

    @Test
    fun `request limits reject malformed sizes and nonfinite percentages`() {
        val invalid = listOf(
            PayrollForecastRequest(0, 100, 0.0, 0.0, 1),
            PayrollForecastRequest(37, 100, 0.0, 0.0, 1),
            PayrollForecastRequest(12, 99, 0.0, 0.0, 1),
            PayrollForecastRequest(12, 50_001, 0.0, 0.0, 1),
            PayrollForecastRequest(12, 100, Double.NaN, 0.0, 1),
            PayrollForecastRequest(12, 100, 200.01, 0.0, 1),
            PayrollForecastRequest(12, 100, 0.0, Double.POSITIVE_INFINITY, 1),
            PayrollForecastRequest(12, 100, 0.0, -0.01, 1),
        )
        invalid.forEach { request -> assertThrows(IllegalArgumentException::class.java) { engine.validate(request) } }
    }

    @Test
    fun `invalid upstream payroll snapshots are rejected`() {
        assertThrows(IllegalArgumentException::class.java) {
            engine.forecast(source.copy(monthlyPayrollRub = Double.NaN), PayrollForecastRequest(1, 100, 0.0, 0.0, 1))
        }
        assertThrows(IllegalArgumentException::class.java) {
            engine.forecast(source.copy(monthlyPayrollRub = -1.0), PayrollForecastRequest(1, 100, 0.0, 0.0, 1))
        }
    }
}
