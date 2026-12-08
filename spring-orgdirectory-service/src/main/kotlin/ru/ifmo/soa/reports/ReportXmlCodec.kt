package ru.ifmo.soa.reports

import org.w3c.dom.Element
import ru.ifmo.soa.core.DirectoryPayrollSnapshot
import java.io.StringReader
import javax.xml.parsers.DocumentBuilderFactory
import org.xml.sax.InputSource

data class ReportSubmission(val id: String, val state: String, val sourceRevision: Long, val cached: Boolean)
data class ReportStatus(
    val id: String,
    val state: String,
    val sourceRevision: Long,
    val cached: Boolean,
    val createdAt: String,
    val error: String?,
    val result: PayrollForecastResult?,
)
data class DocumentStatus(
    val id: String,
    val reportId: String,
    val state: String,
    val externalReference: String,
    val createdAt: String,
    val updatedAt: String,
)

object ReportXmlCodec {
    fun request(xml: String): PayrollForecastRequest {
        val root = parse(xml)
        require(root.tagName == "payrollForecastRequest") { "Ожидался элемент payrollForecastRequest" }
        return PayrollForecastRequest(
            months = root.required("months").toInt(),
            simulations = root.required("simulations").toInt(),
            annualGrowthPercent = root.required("annualGrowthPercent").toDouble(),
            annualVolatilityPercent = root.required("annualVolatilityPercent").toDouble(),
            seed = root.required("seed").toLong(),
        )
    }

    fun decision(xml: String): String {
        val root = parse(xml)
        require(root.tagName == "decision") { "Ожидался элемент decision" }
        return root.textContent.trim().also {
            require(it == "APPROVED" || it == "REJECTED") { "decision должен быть APPROVED или REJECTED" }
        }
    }

    fun submission(value: ReportSubmission) = buildString {
        append("<report><id>").append(value.id).append("</id><state>").append(value.state)
        append("</state><sourceRevision>").append(value.sourceRevision).append("</sourceRevision><cached>")
        append(value.cached).append("</cached></report>")
    }

    fun status(value: ReportStatus) = buildString {
        append("<report><id>").append(value.id).append("</id><state>").append(esc(value.state))
        append("</state><sourceRevision>").append(value.sourceRevision).append("</sourceRevision>")
        append("<cached>").append(value.cached).append("</cached>")
        append("<createdAt>").append(esc(value.createdAt)).append("</createdAt>")
        value.error?.let { append("<error>").append(esc(it)).append("</error>") }
        value.result?.let { append(result(it)) }
        append("</report>")
    }

    fun documents(values: List<DocumentStatus>) = buildString {
        append("<documents>")
        values.forEach { append(document(it)) }
        append("</documents>")
    }

    fun document(value: DocumentStatus) = buildString {
        append("<document><id>").append(value.id).append("</id><reportId>").append(value.reportId)
        append("</reportId><state>").append(esc(value.state)).append("</state><externalReference>")
        append(esc(value.externalReference)).append("</externalReference><createdAt>")
        append(esc(value.createdAt)).append("</createdAt><updatedAt>").append(esc(value.updatedAt))
        append("</updatedAt></document>")
    }

    fun result(value: PayrollForecastResult) = buildString {
        append("<result><algorithmVersion>").append(esc(value.algorithmVersion)).append("</algorithmVersion>")
        append("<disclaimer>").append(esc(value.disclaimer)).append("</disclaimer><source>")
        snapshot(value.source, this)
        append("</source><parameters><months>").append(value.parameters.months)
        append("</months><simulations>").append(value.parameters.simulations)
        append("</simulations><annualGrowthPercent>").append(value.parameters.annualGrowthPercent)
        append("</annualGrowthPercent><annualVolatilityPercent>").append(value.parameters.annualVolatilityPercent)
        append("</annualVolatilityPercent><seed>").append(value.parameters.seed).append("</seed></parameters>")
        append("<points>")
        value.points.forEach { point ->
            append("<point><month>").append(point.month).append("</month><meanRub>").append(point.meanRub)
            append("</meanRub><p05Rub>").append(point.p05Rub).append("</p05Rub><medianRub>")
            append(point.medianRub).append("</medianRub><p95Rub>").append(point.p95Rub)
            append("</p95Rub></point>")
        }
        append("</points></result>")
    }

    private fun snapshot(value: DirectoryPayrollSnapshot, out: StringBuilder) {
        out.append("<revision>").append(value.revision).append("</revision><organizationCount>")
            .append(value.organizationCount).append("</organizationCount><employeeCount>")
            .append(value.employeeCount).append("</employeeCount><employeesWithSalary>")
            .append(value.employeesWithSalary).append("</employeesWithSalary><employeesWithoutSalary>")
            .append(value.employeesWithoutSalary).append("</employeesWithoutSalary><employeesWithInvalidSalary>")
            .append(value.employeesWithInvalidSalary).append("</employeesWithInvalidSalary><monthlyPayrollRub>")
            .append(value.monthlyPayrollRub).append("</monthlyPayrollRub>")
    }

    private fun parse(xml: String): Element {
        require(xml.toByteArray(Charsets.UTF_8).size <= 32_768) { "XML слишком большой" }
        val factory = DocumentBuilderFactory.newInstance().apply {
            setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
            setFeature("http://xml.org/sax/features/external-general-entities", false)
            setFeature("http://xml.org/sax/features/external-parameter-entities", false)
            isXIncludeAware = false
            isExpandEntityReferences = false
        }
        return factory.newDocumentBuilder().parse(InputSource(StringReader(xml))).documentElement
    }

    private fun Element.required(name: String): String {
        val child = (0 until childNodes.length).mapNotNull { childNodes.item(it) as? Element }
            .firstOrNull { it.tagName == name } ?: throw IllegalArgumentException("$name обязателен")
        return child.textContent.trim().also { require(it.isNotEmpty()) { "$name обязателен" } }
    }

    private fun esc(value: String): String = value.replace("&", "&amp;").replace("<", "&lt;")
        .replace(">", "&gt;").replace("\"", "&quot;").replace("'", "&apos;")
}
