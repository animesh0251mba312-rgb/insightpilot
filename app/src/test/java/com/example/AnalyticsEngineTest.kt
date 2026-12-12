package com.example

import com.example.data.DataProfiler
import com.example.data.PiiMasker
import com.example.data.ReportExporter
import com.example.data.SpreadsheetParseException
import com.example.data.SpreadsheetParser
import com.example.data.UrlDatasetFetcher
import com.example.domain.ColumnDataType
import com.example.domain.FileFormat
import com.example.domain.QualityCategory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AnalyticsEngineTest {

    @Test(expected = SpreadsheetParseException.EmptyFile::class)
    fun emptyFileThrowsClearException() {
        SpreadsheetParser.parse("empty.csv", ByteArray(0))
    }

    @Test(expected = SpreadsheetParseException.UnsupportedFormat::class)
    fun unsupportedExtensionThrowsClearException() {
        SpreadsheetParser.parse("notes.pdf", "hello".toByteArray())
    }

    @Test(expected = SpreadsheetParseException.CorruptFile::class)
    fun corruptXlsxThrowsClearException() {
        SpreadsheetParser.parse("broken.xlsx", "not a zip file".toByteArray())
    }

    @Test
    fun csvWithEmptyRowsFlagsUnusableHealthScore() {
        val csv = """
            Customer ID,Gender,Age,State
            ,,,
            ,,,
            ,,,
        """.trimIndent().toByteArray(StandardCharsets.UTF_8)

        val wb = SpreadsheetParser.parse("blank_rows.csv", csv)
        val profile = DataProfiler.profile(wb.fileName, wb.format, wb.sheets.first())

        assertEquals(3, profile.rowCount)
        assertEquals(0, profile.nonEmptyRowCount)
        assertEquals(0, profile.healthScore.score)
        assertTrue(profile.qualityIssues.any { it.category == QualityCategory.EMPTY_ROWS })
    }

    @Test
    fun profilerDetectsIdConstantImbalanceOutliersAndCorrelation() {
        val rows = buildString {
            appendLine("user_id,constant_col,email,phone,full_name,x_val,y_val,churn")
            for (i in 1..20) {
                val x = if (i == 20) 500 else i * 10
                val y = x * 2
                val churn = if (i == 1) "Yes" else "No"
                appendLine("ID_$i,ACTIVE,user$i@example.com,555-123-45${10 + i},Alice Smith,$x,$y,$churn")
            }
            // Add exact duplicate of row 2
            appendLine("ID_2,ACTIVE,user2@example.com,555-123-4512,Alice Smith,20,40,No")
        }.toByteArray(StandardCharsets.UTF_8)

        val wb = SpreadsheetParser.parse("customers.csv", rows)
        val profile = DataProfiler.profile(wb.fileName, wb.format, wb.sheets.first())

        val idCol = profile.columns.first { it.name == "user_id" }
        val constCol = profile.columns.first { it.name == "constant_col" }
        val churnCol = profile.columns.first { it.name == "churn" }
        val xCol = profile.columns.first { it.name == "x_val" }

        assertTrue(idCol.isIdCandidate)
        assertTrue(constCol.isConstant)
        assertTrue(churnCol.isImbalanced)
        assertEquals(ColumnDataType.NUMERIC_INT, xCol.dataType)
        assertTrue((xCol.numericStats?.outlierCount ?: 0) >= 1)
        assertTrue(profile.correlatedPairs.any { it.columnA == "x_val" && it.columnB == "y_val" && it.pearsonR > 0.99 })
        assertTrue(profile.duplicateRowCount >= 1)
        assertTrue(profile.healthScore.score in 1..99)

        // Verify PII masking on sample rows
        val firstSample = profile.maskedSampleRows.first()
        assertEquals("[MASKED_EMAIL]", firstSample["email"])
        assertEquals("[MASKED_PHONE]", firstSample["phone"])
        assertEquals("[MASKED_NAME]", firstSample["full_name"])
        assertFalse(firstSample.values.any { it.contains("example.com") || it.contains("Alice Smith") })

        val md = ReportExporter.buildMarkdownReport(profile, null)
        assertTrue(md.contains("InsightPilot Analytics Advisory Report"))
        assertTrue(md.contains(profile.healthScore.formulaText))
    }

    @Test
    fun piiMaskerRedactsInlineEmailsAndPhonesInGenericColumns() {
        val result = PiiMasker.maskSampleRows(
            headers = listOf("notes", "customer_name"),
            sampleRows = listOf(listOf("Reach bob@acme.org at (415) 555-0199", "Bob Jones"))
        )
        assertEquals("Reach [MASKED_EMAIL] at [MASKED_PHONE]", result.maskedRows[0]["notes"])
        assertEquals("[MASKED_NAME]", result.maskedRows[0]["customer_name"])
    }

    @Test
    fun multiSheetXlsxParsesAllSheetsAccurately() {
        val xlsxBytes = buildSyntheticMultiSheetXlsx()
        val wb = SpreadsheetParser.parse("multi.xlsx", xlsxBytes)

        assertEquals(FileFormat.XLSX, wb.format)
        assertEquals(2, wb.sheets.size)
        assertEquals("Sales", wb.sheets[0].name)
        assertEquals("Targets", wb.sheets[1].name)
        assertEquals(listOf("Region", "Revenue"), wb.sheets[0].headers)
        assertEquals(listOf("North", "1250"), wb.sheets[0].rows[0])
    }

    @Test
    fun prefixedNamespaceAndExtensionlessXlsxParsesCleanly() {
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zos ->
            fun put(name: String, content: String) {
                zos.putNextEntry(ZipEntry(name))
                zos.write(content.toByteArray(StandardCharsets.UTF_8))
                zos.closeEntry()
            }
            put(
                "xl/workbook.xml",
                """
                <?xml version="1.0" encoding="UTF-8"?>
                <x:workbook xmlns:x="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
                  <x:sheets><x:sheet name="Data" sheetId="1" r:id="rId1"/></x:sheets>
                </x:workbook>
                """.trimIndent()
            )
            put(
                "xl/_rels/workbook.xml.rels",
                """
                <?xml version="1.0" encoding="UTF-8"?>
                <Relationships>
                  <Relationship Id="rId1" Target="./worksheets/sheet1.xml"/>
                </Relationships>
                """.trimIndent()
            )
            put(
                "xl/worksheets/sheet1.xml",
                """
                <?xml version="1.0" encoding="UTF-8"?>
                <x:worksheet xmlns:x="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
                  <x:sheetData>
                    <x:row r="1"><x:c r="A1" t="inlineStr"><x:is><x:t>Metric</x:t></x:is></x:c><x:c r="B1" t="inlineStr"><x:is><x:t>Score</x:t></x:is></x:c></x:row>
                    <x:row r="2"><x:c r="A2" t="inlineStr"><x:is><x:t>NPS</x:t></x:is></x:c><x:c r="B2"><x:v>72</x:v></x:c></x:row>
                  </x:sheetData>
                </x:worksheet>
                """.trimIndent()
            )
        }
        val wb = SpreadsheetParser.parse("document_1234", baos.toByteArray(), "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet")
        assertEquals(FileFormat.XLSX, wb.format)
        assertEquals(listOf("Metric", "Score"), wb.sheets.first().headers)
        assertEquals(listOf("NPS", "72"), wb.sheets.first().rows.first())
    }

    @Test
    fun extensionlessCsvWithExcelOrOctetMimeParsesCleanly() {
        val csvBytes = "colA,colB\n10,alpha\n20,beta\n".toByteArray(StandardCharsets.UTF_8)
        val wb1 = SpreadsheetParser.parse("document_99", csvBytes, "application/vnd.ms-excel")
        val wb2 = SpreadsheetParser.parse("document_100", csvBytes, "application/octet-stream")
        assertEquals(FileFormat.CSV, wb1.format)
        assertEquals(FileFormat.CSV, wb2.format)
        assertEquals(listOf("10", "alpha"), wb1.sheets.first().rows.first())
    }

    @Test
    fun bundledCustomerChurnCsvProfilesCleanly() {
        val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val bytes = context.assets.open("uploads/customer_churn_test_26643918.csv").use { it.readBytes() }
        val wb = SpreadsheetParser.parse("customer_churn_test_26643918.csv", bytes)
        val profile = DataProfiler.profile(wb.fileName, wb.format, wb.sheets.first())
        assertEquals(10, profile.columnCount)
        assertEquals(500, profile.rowCount)
        assertEquals(500, profile.nonEmptyRowCount)
        assertTrue(profile.columns.first { it.name == "CustomerID" }.isIdCandidate)
        assertEquals(12, profile.columns.first { it.name == "Age" }.missingCount)
        assertEquals(8, profile.columns.first { it.name == "City" }.missingCount)
        assertEquals(10, profile.columns.first { it.name == "TotalCharges" }.missingCount)
        assertEquals(ColumnDataType.NUMERIC_INT, profile.columns.first { it.name == "TenureMonths" }.dataType)
        assertEquals(ColumnDataType.NUMERIC_DECIMAL, profile.columns.first { it.name == "TotalCharges" }.dataType)
        assertEquals(ColumnDataType.BOOLEAN, profile.columns.first { it.name == "Churn" }.dataType)
        assertTrue(profile.qualityIssues.any { it.category == QualityCategory.MISSING_DATA })
        assertTrue(profile.correlatedPairs.any {
            (it.columnA == "TenureMonths" && it.columnB == "TotalCharges") ||
                (it.columnA == "TotalCharges" && it.columnB == "TenureMonths")
        })
        assertTrue(profile.healthScore.score in 50..100)
    }

    @Test
    fun urlNormalizerConvertsGoogleSheetsAndGithubBlobLinks() {
        val gsheet = UrlDatasetFetcher.normalizeDatasetUrl(
            "https://docs.google.com/spreadsheets/d/1BxiMVs0XRA5nFMdKvBdBZjgmUUqptlbs74OgvE2upms/edit#gid=0"
        )
        assertEquals(
            "https://docs.google.com/spreadsheets/d/1BxiMVs0XRA5nFMdKvBdBZjgmUUqptlbs74OgvE2upms/export?format=xlsx",
            gsheet
        )

        val ghRaw = UrlDatasetFetcher.normalizeDatasetUrl(
            "https://github.com/plotly/datasets/blob/master/2014_usa_states.csv"
        )
        assertEquals(
            "https://raw.githubusercontent.com/plotly/datasets/master/2014_usa_states.csv",
            ghRaw
        )
    }

    @Test(expected = SpreadsheetParseException.UnsupportedFormat::class)
    fun urlNormalizerRejectsBlankOrInvalidScheme() {
        UrlDatasetFetcher.normalizeDatasetUrl("ftp://example.com/data.csv")
    }

    private fun buildSyntheticMultiSheetXlsx(): ByteArray {
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zos ->
            fun put(name: String, content: String) {
                zos.putNextEntry(ZipEntry(name))
                zos.write(content.toByteArray(StandardCharsets.UTF_8))
                zos.closeEntry()
            }

            put(
                "xl/workbook.xml",
                """
                <?xml version="1.0" encoding="UTF-8"?>
                <workbook xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
                  <sheets>
                    <sheet name="Sales" sheetId="1" r:id="rId1"/>
                    <sheet name="Targets" sheetId="2" r:id="rId2"/>
                  </sheets>
                </workbook>
                """.trimIndent()
            )
            put(
                "xl/_rels/workbook.xml.rels",
                """
                <?xml version="1.0" encoding="UTF-8"?>
                <Relationships>
                  <Relationship Id="rId1" Target="worksheets/sheet1.xml"/>
                  <Relationship Id="rId2" Target="worksheets/sheet2.xml"/>
                </Relationships>
                """.trimIndent()
            )
            put(
                "xl/sharedStrings.xml",
                """
                <?xml version="1.0" encoding="UTF-8"?>
                <sst>
                  <si><t>Region</t></si>
                  <si><t>Revenue</t></si>
                  <si><t>North</t></si>
                  <si><t>Goal</t></si>
                </sst>
                """.trimIndent()
            )
            put(
                "xl/worksheets/sheet1.xml",
                """
                <?xml version="1.0" encoding="UTF-8"?>
                <worksheet>
                  <sheetData>
                    <row r="1"><c r="A1" t="s"><v>0</v></c><c r="B1" t="s"><v>1</v></c></row>
                    <row r="2"><c r="A2" t="s"><v>2</v></c><c r="B2"><v>1250</v></c></row>
                  </sheetData>
                </worksheet>
                """.trimIndent()
            )
            put(
                "xl/worksheets/sheet2.xml",
                """
                <?xml version="1.0" encoding="UTF-8"?>
                <worksheet>
                  <sheetData>
                    <row r="1"><c r="A1" t="s"><v>3</v></c></row>
                    <row r="2"><c r="A2"><v>5000</v></c></row>
                  </sheetData>
                </worksheet>
                """.trimIndent()
            )
        }
        return baos.toByteArray()
    }
}
