package ru.ifmo.soa.reports

import ru.ifmo.soa.core.DirectoryPayrollSnapshot
import java.util.Locale
import java.util.Random
import kotlin.math.pow
import kotlin.math.sqrt

const val PAYROLL_ALGORITHM_VERSION = "monte-carlo-payroll-v1"
const val PAYROLL_FORECAST_DISCLAIMER =
    "Scenario based on the submitted annual growth and volatility assumptions; it is not a statistically trained forecast. Salary values are treated as monthly RUB."

data class PayrollForecastRequest(
    val months: Int,
    val simulations: Int,
    val annualGrowthPercent: Double,
    val annualVolatilityPercent: Double,
    val seed: Long,
)

data class PayrollForecastPoint(
    val month: Int,
    val meanRub: Double,
    val p05Rub: Double,
    val medianRub: Double,
    val p95Rub: Double,
)

data class PayrollForecastResult(
    val algorithmVersion: String,
    val disclaimer: String,
    val source: DirectoryPayrollSnapshot,
    val parameters: PayrollForecastRequest,
    val points: List<PayrollForecastPoint>,
)

class PayrollForecastEngine {
    fun validate(request: PayrollForecastRequest) {
        require(request.months in 1..36) { "months должен быть от 1 до 36" }
        require(request.simulations in 100..50_000) { "simulations должен быть от 100 до 50000" }
        require(request.annualGrowthPercent.isFinite() && request.annualGrowthPercent in -100.0..200.0) {
            "annualGrowthPercent должен быть от -100 до 200"
        }
        require(request.annualVolatilityPercent.isFinite() && request.annualVolatilityPercent in 0.0..100.0) {
            "annualVolatilityPercent должен быть от 0 до 100"
        }
    }

    fun forecast(source: DirectoryPayrollSnapshot, request: PayrollForecastRequest): PayrollForecastResult {
        validate(request)
        require(source.monthlyPayrollRub.isFinite() && source.monthlyPayrollRub >= 0.0) {
            "Исходный фонд оплаты труда должен быть конечным и неотрицательным"
        }
        val random = Random(request.seed)
        val annualGrowth = request.annualGrowthPercent / 100.0
        val monthlyGrowth = (1.0 + annualGrowth).pow(1.0 / 12.0) - 1.0
        val monthlyVolatility = request.annualVolatilityPercent / 100.0 / sqrt(12.0)
        var current = DoubleArray(request.simulations) { source.monthlyPayrollRub }
        val points = ArrayList<PayrollForecastPoint>(request.months)

        for (month in 1..request.months) {
            val values = DoubleArray(request.simulations)
            var sum = 0.0
            for (simulation in current.indices) {
                val gaussian = random.nextGaussian()
                val monthlyReturn = (monthlyGrowth + monthlyVolatility * gaussian).coerceIn(-1.0, 1.0)
                val value = (current[simulation] * (1.0 + monthlyReturn)).coerceAtMost(1.0e15)
                values[simulation] = value
                sum += value
            }
            values.sort()
            points += PayrollForecastPoint(
                month = month,
                meanRub = round2(sum / request.simulations),
                p05Rub = round2(percentile(values, 0.05)),
                medianRub = round2(percentile(values, 0.50)),
                p95Rub = round2(percentile(values, 0.95)),
            )
            current = values.copyOf()
        }
        return PayrollForecastResult(
            algorithmVersion = PAYROLL_ALGORITHM_VERSION,
            disclaimer = PAYROLL_FORECAST_DISCLAIMER,
            source = source,
            parameters = request,
            points = points,
        )
    }

    fun csv(result: PayrollForecastResult): ByteArray = buildString {
        appendLine("record_type,source_revision,salary_unit,interpretation,month,mean_rub,p05_rub,median_rub,p95_rub,organizations,employees,employees_with_salary,employees_without_salary,employees_with_invalid_salary")
        append("metadata,").append(result.source.revision).append(",monthly_RUB,")
            .append(csvField(result.disclaimer)).append(",,,,,,")
            .append(result.source.organizationCount).append(',').append(result.source.employeeCount).append(',')
            .append(result.source.employeesWithSalary).append(',').append(result.source.employeesWithoutSalary).append(',')
            .append(result.source.employeesWithInvalidSalary).appendLine()
        result.points.forEach { point ->
            append("forecast,").append(result.source.revision).append(",monthly_RUB,")
                .append(csvField(result.disclaimer)).append(',').append(point.month).append(',')
                .append(format(point.meanRub)).append(',')
                .append(format(point.p05Rub)).append(',')
                .append(format(point.medianRub)).append(',')
                .append(format(point.p95Rub)).append(',')
                .append(result.source.organizationCount).append(',').append(result.source.employeeCount).append(',')
                .append(result.source.employeesWithSalary).append(',').append(result.source.employeesWithoutSalary).append(',')
                .append(result.source.employeesWithInvalidSalary).appendLine()
        }
    }.toByteArray(Charsets.UTF_8)

    fun pdf(result: PayrollForecastResult): ByteArray {
        val document = org.apache.pdfbox.pdmodel.PDDocument()
        document.use {
            val page = org.apache.pdfbox.pdmodel.PDPage(org.apache.pdfbox.pdmodel.common.PDRectangle.LETTER)
            document.addPage(page)
            org.apache.pdfbox.pdmodel.PDPageContentStream(document, page).use { content ->
                content.beginText()
                content.setFont(
                    org.apache.pdfbox.pdmodel.font.PDType1Font(org.apache.pdfbox.pdmodel.font.Standard14Fonts.FontName.HELVETICA),
                    9f,
                )
                content.newLineAtOffset(36f, 740f)
                val lines = buildList {
                    add("Payroll scenario report")
                    add("Assumption: salary values are monthly RUB.")
                    add("This is an assumption-based scenario, not a statistically trained forecast.")
                    add("Source revision: ${result.source.revision}; organizations: ${result.source.organizationCount}.")
                    add("Employees: ${result.source.employeeCount}; priced: ${result.source.employeesWithSalary}; missing salary: ${result.source.employeesWithoutSalary}; invalid salary: ${result.source.employeesWithInvalidSalary}.")
                    add("Baseline monthly payroll RUB: ${format(result.source.monthlyPayrollRub)}.")
                    add("Annual growth: ${format(result.parameters.annualGrowthPercent)}%; volatility: ${format(result.parameters.annualVolatilityPercent)}%; simulations: ${result.parameters.simulations}.")
                    add("")
                    add("Month | Mean RUB | P05 RUB | Median RUB | P95 RUB")
                    result.points.forEach { add("${it.month} | ${format(it.meanRub)} | ${format(it.p05Rub)} | ${format(it.medianRub)} | ${format(it.p95Rub)}") }
                }
                for (line in lines) {
                    content.showText(line.toPdfAscii())
                    content.newLineAtOffset(0f, -14f)
                }
                content.endText()
            }
            return java.io.ByteArrayOutputStream().also(document::save).toByteArray()
        }
    }

    private fun percentile(sorted: DoubleArray, fraction: Double): Double {
        if (sorted.isEmpty()) return 0.0
        val index = ((sorted.size - 1) * fraction).toInt().coerceIn(sorted.indices)
        return sorted[index]
    }

    private fun round2(value: Double): Double = kotlin.math.round(value * 100.0) / 100.0

    private fun format(value: Double): String = String.format(Locale.ROOT, "%.2f", value)

    private fun csvField(value: String): String = "\"${value.replace("\"", "\"\"")}\""

    private fun String.toPdfAscii(): String = map { if (it.code in 32..126) it else '?' }
        .joinToString("").replace("\\", "\\\\").replace("(", "\\(").replace(")", "\\)")
}
