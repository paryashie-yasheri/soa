package ru.ifmo.soa.reports

import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.PDPage
import org.apache.pdfbox.pdmodel.PDPageContentStream
import org.apache.pdfbox.pdmodel.common.PDRectangle
import org.apache.pdfbox.pdmodel.font.PDType0Font
import java.io.ByteArrayOutputStream
import java.util.Locale

internal object PayrollReportPdf {
    const val FORMAT_VERSION = "pdf-v4"

    // ГОСТ 7.32–2017, section 6: A4 and margins of 30 / 15 / 20 / 20 mm.
    private const val POINTS_PER_MM = 72f / 25.4f
    private const val LEFT = 30f * POINTS_PER_MM
    private const val MARGIN = 20f * POINTS_PER_MM
    private val pageSize = PDRectangle.A4
    private val right = pageSize.width - 15f * POINTS_PER_MM
    private class Fonts(document: PDDocument) {
        val regular = load(document, "Regular")
        val bold = load(document, "Bold")
        val italic = load(document, "Italic")

        private fun load(document: PDDocument, style: String): PDType0Font =
            checkNotNull(PayrollReportPdf::class.java.getResourceAsStream("/fonts/LiberationSerif-$style.ttf"))
                .use { PDType0Font.load(document, it) }
    }

    fun render(result: PayrollForecastResult): ByteArray = PDDocument().use { document ->
        val fonts = Fonts(document)
        document.documentInformation.title = "Отчёт о моделировании фонда оплаты труда"
        val cover = PDPage(pageSize)
        document.addPage(cover)
        PDPageContentStream(document, cover).use { stream ->
            PageLayout(stream, fonts).titlePage(result)
        }
        var nextRow = 0
        var conclusionPlaced = false
        do {
            val page = PDPage(pageSize)
            document.addPage(page)
            val pageNumber = document.numberOfPages
            PDPageContentStream(document, page).use { stream ->
                val layout = PageLayout(stream, fonts)
                if (pageNumber == 2) {
                    layout.summary(result)
                    layout.line("3  Результаты моделирования", fonts.bold, 14f, 22f)
                    layout.line("Таблица 1 — Месячный фонд оплаты труда, руб.")
                } else {
                    layout.line("Продолжение таблицы 1")
                }
                layout.tableHeader()
                while (nextRow < result.points.size && layout.canFitRow()) {
                    layout.tableRow(result.points[nextRow++])
                }
                if (nextRow == result.points.size && layout.canFitConclusion()) {
                    layout.conclusion(result)
                    conclusionPlaced = true
                }
                layout.footer(pageNumber)
            }
        } while (nextRow < result.points.size)
        if (!conclusionPlaced) {
            val page = PDPage(pageSize)
            document.addPage(page)
            PDPageContentStream(document, page).use { stream ->
                val layout = PageLayout(stream, fonts)
                layout.conclusion(result)
                layout.footer(document.numberOfPages)
            }
        }
        ByteArrayOutputStream().also(document::save).toByteArray()
    }

    private class PageLayout(private val stream: PDPageContentStream, fonts: Fonts) {
        private val regular = fonts.regular
        private val bold = fonts.bold
        private val italic = fonts.italic
        private var y = pageSize.height - MARGIN - 18f
        private val columnWidth = (right - LEFT - 44f) / 4f

        fun titlePage(result: PayrollForecastResult) {
            centered("КАТАЛОГ ОРГАНИЗАЦИЙ", pageSize.height - MARGIN - 30f, bold, 12f)
            val titleY = pageSize.height * 0.59f
            centered("ОТЧЁТ", titleY, bold, 16f)
            centered("МОДЕЛИРОВАНИЕ МЕСЯЧНОГО", titleY - 38f, bold, 19f)
            centered("ФОНДА ОПЛАТЫ ТРУДА", titleY - 64f, bold, 19f)
            centered("Версия исходных данных ${result.source.revision}", titleY - 113f, regular, 12f)
            centered("Алгоритм: ${result.algorithmVersion}", titleY - 131f, regular, 12f)
        }

        fun summary(result: PayrollForecastResult) {
            val source = result.source
            val parameters = result.parameters
            val months = result.points.size
            val updates = months.toLong() * parameters.simulations

            centered("РЕФЕРАТ", y, bold, 14f)
            y -= 25f
            paragraph("Объект моделирования — месячный фонд оплаты труда организаций. Расчёт выполнен методом Монте-Карло по данным каталога организаций. Горизонт моделирования, мес. — $months.")
            y -= 13f

            line("1  Исходные данные", bold, 14f, 22f)
            line("Базовый месячный фонд оплаты труда: ${amount(source.monthlyPayrollRub)} руб.", bold)
            line("Число организаций — ${count(source.organizationCount)}, работников — ${count(source.employeeCount)}.")
            paragraph("Учтена оплата труда ${count(source.employeesWithSalary)} работников. Число работников без сведений об оплате труда — ${count(source.employeesWithoutSalary)}, с некорректными значениями — ${count(source.employeesWithInvalidSalary)}.")
            y -= 13f

            line("2  Методика и объём вычислений", bold, 14f, 22f)
            line("Число расчётов месячного фонда — ${count(updates)}", bold)
            line("Число сценариев — ${count(parameters.simulations)}, число месяцев — $months.")
            paragraph("Для каждого расчёта генерируется нормально распределённая случайная величина. Результаты каждого месяца сортируются для определения 5-го и 95-го процентилей и медианы.")
            line("Годовой темп роста — ${amount(parameters.annualGrowthPercent)} %, волатильность — ${amount(parameters.annualVolatilityPercent)} %.")
            line("Начальное значение генератора — ${parameters.seed}")
            paragraph("Оплата труда учитывается в рублях за месяц. Расчёт отражает заданные допущения и не использует модель, обученную на исторических данных.", italic)
            y -= 13f
        }

        private fun paragraph(value: String, font: PDType0Font = regular) {
            var current = ""
            for (word in value.split(' ')) {
                val candidate = if (current.isEmpty()) word else "$current $word"
                if (current.isNotEmpty() && width(candidate, font, 12f) > right - LEFT) {
                    line(current, font)
                    current = word
                } else {
                    current = candidate
                }
            }
            if (current.isNotEmpty()) line(current, font)
        }

        fun line(value: String, font: PDType0Font = regular, size: Float = 12f, advance: Float = 18f) {
            text(value, LEFT, y, font, size)
            y -= advance
        }

        fun tableHeader() {
            rule(y + 12f, 0.8f)
            row(listOf("Месяц", "Среднее", "P05", "Медиана", "P95"), bold)
            rule(y + 12f, 0.8f)
        }

        fun canFitRow(): Boolean = y - 6f >= MARGIN

        fun tableRow(point: PayrollForecastPoint) {
            row(listOf(point.month.toString(), amount(point.meanRub), amount(point.p05Rub),
                amount(point.medianRub), amount(point.p95Rub)), regular)
            rule(y + 12f, 0.25f)
        }

        private fun row(cells: List<String>, font: PDType0Font) {
            text(cells.first(), LEFT + 3f, y, font, 12f)
            cells.drop(1).forEachIndexed { index, value ->
                val end = LEFT + 44f + (index + 1) * columnWidth - 3f
                val size = minOf(12f, 12f * (columnWidth - 6f) / width(value, font, 12f))
                text(value, end - width(value, font, size), y, font, size)
            }
            y -= 18f
        }

        fun canFitConclusion(): Boolean = y >= MARGIN + 98f

        fun conclusion(result: PayrollForecastResult) {
            y -= 14f
            centered("ЗАКЛЮЧЕНИЕ", y, bold, 14f)
            y -= 25f
            result.points.lastOrNull()?.let { final ->
                paragraph("В последнем месяце расчётного периода (месяц ${final.month}) медиана фонда оплаты труда составляет ${amount(final.medianRub)} руб. Значения 5-го и 95-го процентилей составляют ${amount(final.p05Rub)} и ${amount(final.p95Rub)} руб. соответственно.")
            }
        }

        private fun centered(value: String, at: Float, font: PDType0Font, size: Float) {
            text(value, LEFT + (right - LEFT - width(value, font, size)) / 2f, at, font, size)
        }

        fun footer(pageNumber: Int) {
            val value = pageNumber.toString()
            text(value, (pageSize.width - width(value, regular, 12f)) / 2f, MARGIN / 2f, regular, 12f)
        }

        private fun text(value: String, x: Float, y: Float, font: PDType0Font, size: Float) {
            stream.beginText()
            stream.setFont(font, size)
            stream.newLineAtOffset(x, y)
            stream.showText(value)
            stream.endText()
        }

        private fun rule(at: Float, weight: Float) {
            stream.setLineWidth(weight)
            stream.moveTo(LEFT, at)
            stream.lineTo(right, at)
            stream.stroke()
        }
    }

    private fun count(value: Long) = String.format(Locale.ROOT, "%,d", value).replace(',', '\u00a0')
    private fun count(value: Int) = count(value.toLong())
    private fun amount(value: Double) = String.format(Locale.ROOT, "%,.2f", value).replace(',', '\u00a0').replace('.', ',')
    private fun width(value: String, font: PDType0Font, size: Float) = font.getStringWidth(value) * size / 1000f
}
