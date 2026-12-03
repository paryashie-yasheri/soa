package ru.ifmo.soa.reports

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class ReportXmlCodecTest {
    @Test
    fun `parses valid forecast parameters`() {
        val request = ReportXmlCodec.request(
            """<payrollForecastRequest><months>12</months><simulations>10000</simulations><annualGrowthPercent>5.5</annualGrowthPercent><annualVolatilityPercent>12</annualVolatilityPercent><seed>67322</seed></payrollForecastRequest>""",
        )
        assertEquals(PayrollForecastRequest(12, 10_000, 5.5, 12.0, 67322), request)
    }

    @Test
    fun `rejects missing fields invalid root and external entities`() {
        assertThrows<IllegalArgumentException> { ReportXmlCodec.request("<payrollForecastRequest/>") }
        assertThrows<IllegalArgumentException> {
            ReportXmlCodec.request("<wrong><months>1</months></wrong>")
        }
        val xxe = """<!DOCTYPE x [<!ENTITY leak SYSTEM "file:///etc/passwd">]><payrollForecastRequest><months>&leak;</months></payrollForecastRequest>"""
        assertThrows<Exception> { ReportXmlCodec.request(xxe) }
    }

    @Test
    fun `limits request body size and validates document decisions`() {
        val oversized = "<payrollForecastRequest><months>${"1".repeat(33_000)}</months></payrollForecastRequest>"
        assertThrows<IllegalArgumentException> { ReportXmlCodec.request(oversized) }
        assertEquals("APPROVED", ReportXmlCodec.decision("<decision>APPROVED</decision>"))
        assertEquals("REJECTED", ReportXmlCodec.decision("<decision>REJECTED</decision>"))
        assertThrows<IllegalArgumentException> { ReportXmlCodec.decision("<decision>approve</decision>") }
        assertThrows<IllegalArgumentException> { ReportXmlCodec.decision("<decision/> ") }
    }

    @Test
    fun `escapes report errors before returning xml`() {
        val xml = ReportXmlCodec.status(ReportStatus("abc", "FAILED", 2, false, "now", "<script>&", null))
        assertTrue(xml.contains("&lt;script&gt;&amp;"))
        assertFalse(xml.contains("<script>"))
    }
}
