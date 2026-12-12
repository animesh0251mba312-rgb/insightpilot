package com.example.data

import com.example.domain.FileFormat
import com.example.domain.ParsedSheet
import com.example.domain.ParsedWorkbook
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.ByteArrayInputStream
import java.io.InputStreamReader
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import java.util.zip.ZipInputStream
import kotlin.math.pow

sealed class SpreadsheetParseException(message: String) : Exception(message) {
    class EmptyFile(message: String) : SpreadsheetParseException(message)
    class UnsupportedFormat(message: String) : SpreadsheetParseException(message)
    class CorruptFile(message: String) : SpreadsheetParseException(message)
}

object SpreadsheetParser {

    fun parse(fileName: String, bytes: ByteArray, mimeType: String? = null): ParsedWorkbook {
        if (bytes.isEmpty()) {
            throw SpreadsheetParseException.EmptyFile("The selected file \"$fileName\" is empty (0 bytes).")
        }

        val ext = fileName.substringAfterLast('.', "").lowercase(Locale.ROOT)
        val isZipMagic = bytes.size >= 4 &&
            bytes[0] == 0x50.toByte() && bytes[1] == 0x4B.toByte() &&
            bytes[2] == 0x03.toByte() && bytes[3] == 0x04.toByte()
        val isOle2Magic = bytes.size >= 8 &&
            bytes[0] == 0xD0.toByte() && bytes[1] == 0xCF.toByte() &&
            bytes[2] == 0x11.toByte() && bytes[3] == 0xE0.toByte() &&
            bytes[4] == 0xA1.toByte() && bytes[5] == 0xB1.toByte() &&
            bytes[6] == 0x1A.toByte() && bytes[7] == 0xE1.toByte()

        val isExcelMime = mimeType?.lowercase(Locale.ROOT)?.let {
            it.contains("spreadsheetml") || it.contains("ms-excel") || it.contains("excel")
        } == true
        val isCsvMime = mimeType?.lowercase(Locale.ROOT)?.let {
            it.contains("csv") || it == "text/plain" || it == "text/tab-separated-values" || it == "application/octet-stream"
        } == true

        return when {
            ext == "xlsx" || ext == "xlsm" -> {
                if (isOle2Magic) {
                    throw SpreadsheetParseException.CorruptFile(
                        "\"$fileName\" appears to be encrypted/password-protected or an older .xls file renamed to .$ext."
                    )
                }
                if (!isZipMagic) {
                    throw SpreadsheetParseException.CorruptFile(
                        "\"$fileName\" is not a valid .$ext archive (corrupt or mismatched file format)."
                    )
                }
                ParsedWorkbook(fileName, FileFormat.XLSX, parseXlsx(bytes))
            }
            ext == "xls" -> {
                if (isZipMagic) {
                    ParsedWorkbook(fileName, FileFormat.XLSX, parseXlsx(bytes))
                } else if (isOle2Magic) {
                    ParsedWorkbook(fileName, FileFormat.XLS, parseXls(bytes))
                } else {
                    if (looksLikePlainText(bytes)) {
                        ParsedWorkbook(fileName, FileFormat.CSV, listOf(parseCsv(bytes, "Sheet1")))
                    } else {
                        throw SpreadsheetParseException.CorruptFile(
                            "\"$fileName\" is not a valid .xls workbook (invalid binary header)."
                        )
                    }
                }
            }
            ext == "csv" || ext == "tsv" || ext == "txt" -> {
                if (isZipMagic || isOle2Magic || !looksLikePlainText(bytes)) {
                    throw SpreadsheetParseException.CorruptFile(
                        "\"$fileName\" appears to be binary or corrupt rather than a valid UTF-8/ASCII CSV file."
                    )
                }
                ParsedWorkbook(fileName, FileFormat.CSV, listOf(parseCsv(bytes, "CSV Data")))
            }
            ext.isBlank() || isExcelMime || isCsvMime -> {
                when {
                    isZipMagic -> ParsedWorkbook(fileName, FileFormat.XLSX, parseXlsx(bytes))
                    isOle2Magic -> ParsedWorkbook(fileName, FileFormat.XLS, parseXls(bytes))
                    looksLikePlainText(bytes) ->
                        ParsedWorkbook(fileName, FileFormat.CSV, listOf(parseCsv(bytes, "CSV Data")))
                    else -> throw SpreadsheetParseException.UnsupportedFormat(
                        "Unsupported file \"$fileName\". Please upload a .csv, .xlsx, or .xls file."
                    )
                }
            }
            else -> throw SpreadsheetParseException.UnsupportedFormat(
                "Unsupported file type \".$ext\". Please upload a .csv, .xlsx, or .xls file."
            )
        }
    }

    private fun looksLikePlainText(bytes: ByteArray): Boolean {
        val sampleLen = minOf(bytes.size, 4096)
        var controlCount = 0
        for (i in 0 until sampleLen) {
            val b = bytes[i].toInt() and 0xFF
            if (b == 0) return false
            if (b < 0x09 || (b in 0x0E..0x1F)) {
                controlCount++
            }
        }
        return controlCount.toDouble() / sampleLen < 0.05
    }

    // -------------------------------------------------------------------------
    // CSV PARSER (RFC 4180 + BOM + delimiter detection)
    // -------------------------------------------------------------------------
    fun parseCsv(bytes: ByteArray, sheetName: String = "CSV Data"): ParsedSheet {
        var text = String(bytes, StandardCharsets.UTF_8)
        if (text.startsWith("\uFEFF")) {
            text = text.substring(1)
        }
        if (text.isBlank()) {
            throw SpreadsheetParseException.EmptyFile("The CSV file contains only whitespace.")
        }

        val delimiter = detectDelimiter(text)
        val rawRows = parseDelimitedText(text, delimiter)
        if (rawRows.isEmpty()) {
            throw SpreadsheetParseException.EmptyFile("No rows could be read from the CSV file.")
        }

        val firstNonEmptyIdx = rawRows.indexOfFirst { row -> row.any { it.isNotBlank() } }
        if (firstNonEmptyIdx == -1) {
            throw SpreadsheetParseException.EmptyFile("The CSV file has no headers or data.")
        }

        val rawHeaders = rawRows[firstNonEmptyIdx]
        val headers = normalizeHeaders(rawHeaders)
        if (headers.isEmpty()) {
            throw SpreadsheetParseException.EmptyFile("No column headers were found in the CSV file.")
        }

        val colCount = headers.size
        val dataRows = rawRows.drop(firstNonEmptyIdx + 1).map { row ->
            normalizeRowWidth(row, colCount)
        }

        return ParsedSheet(
            name = sheetName,
            headers = headers,
            rows = dataRows
        )
    }

    private fun detectDelimiter(text: String): Char {
        val firstLines = text.lineSequence().filter { it.isNotBlank() }.take(5).toList()
        if (firstLines.isEmpty()) return ','
        val candidates = listOf(',', ';', '\t', '|')
        return candidates.maxByOrNull { delim ->
            firstLines.sumOf { line -> countUnquotedOccurrences(line, delim) }
        } ?: ','
    }

    private fun countUnquotedOccurrences(line: String, target: Char): Int {
        var inQuotes = false
        var count = 0
        for (ch in line) {
            if (ch == '"') inQuotes = !inQuotes
            else if (!inQuotes && ch == target) count++
        }
        return count
    }

    private fun parseDelimitedText(text: String, delimiter: Char): List<List<String>> {
        val rows = mutableListOf<List<String>>()
        var currentRow = mutableListOf<String>()
        val field = StringBuilder()
        var inQuotes = false
        var i = 0
        val len = text.length

        while (i < len) {
            val ch = text[i]
            if (inQuotes) {
                if (ch == '"') {
                    if (i + 1 < len && text[i + 1] == '"') {
                        field.append('"')
                        i += 2
                        continue
                    } else {
                        inQuotes = false
                    }
                } else {
                    field.append(ch)
                }
            } else {
                when (ch) {
                    '"' -> {
                        if (field.isEmpty()) {
                            inQuotes = true
                        } else {
                            field.append(ch)
                        }
                    }
                    delimiter -> {
                        currentRow.add(field.toString().trim())
                        field.clear()
                    }
                    '\r' -> {
                        currentRow.add(field.toString().trim())
                        field.clear()
                        rows.add(currentRow)
                        currentRow = mutableListOf()
                        if (i + 1 < len && text[i + 1] == '\n') {
                            i++
                        }
                    }
                    '\n' -> {
                        currentRow.add(field.toString().trim())
                        field.clear()
                        rows.add(currentRow)
                        currentRow = mutableListOf()
                    }
                    else -> field.append(ch)
                }
            }
            i++
        }

        if (field.isNotEmpty() || currentRow.isNotEmpty()) {
            currentRow.add(field.toString().trim())
            rows.add(currentRow)
        }
        return rows
    }

    // -------------------------------------------------------------------------
    // XLSX PARSER (OOXML ZIP + XmlPullParser)
    // -------------------------------------------------------------------------
    private fun parseXlsx(bytes: ByteArray): List<ParsedSheet> {
        val entries = mutableMapOf<String, ByteArray>()
        val entriesLower = mutableMapOf<String, ByteArray>()
        try {
            ZipInputStream(ByteArrayInputStream(bytes)).use { zis ->
                var entry = zis.nextEntry
                while (entry != null) {
                    if (!entry.isDirectory) {
                        val normalizedName = entry.name.replace('\\', '/').trimStart('/')
                        val data = zis.readBytes()
                        entries[normalizedName] = data
                        entriesLower[normalizedName.lowercase(Locale.ROOT)] = data
                    }
                    zis.closeEntry()
                    entry = zis.nextEntry
                }
            }
        } catch (e: Exception) {
            throw SpreadsheetParseException.CorruptFile("Failed to read .xlsx archive: ${e.message ?: "corrupt ZIP"}.")
        }

        fun findEntry(path: String): ByteArray? =
            entries[path] ?: entriesLower[path.lowercase(Locale.ROOT)]

        val workbookXml = findEntry("xl/workbook.xml")
            ?: throw SpreadsheetParseException.CorruptFile("Invalid .xlsx file: missing xl/workbook.xml.")

        val relsXml = findEntry("xl/_rels/workbook.xml.rels")
        val relMap = if (relsXml != null) parseWorkbookRels(relsXml) else emptyMap()
        val sheetRefs = parseWorkbookSheets(workbookXml)
        if (sheetRefs.isEmpty()) {
            throw SpreadsheetParseException.EmptyFile("The .xlsx workbook contains no sheets.")
        }

        val sharedStrings = findEntry("xl/sharedStrings.xml")?.let { parseSharedStrings(it) } ?: emptyList()
        val dateStyleIndices = findEntry("xl/styles.xml")?.let { parseDateStyleIndices(it) } ?: emptySet()

        val parsedSheets = mutableListOf<ParsedSheet>()
        for ((index, sheetRef) in sheetRefs.withIndex()) {
            val targetPath = relMap[sheetRef.relId]?.let { target ->
                normalizeXlTargetPath(target)
            } ?: "xl/worksheets/sheet${index + 1}.xml"

            val sheetBytes = findEntry(targetPath) ?: continue
            val rawRows = parseXlsxWorksheet(sheetBytes, sharedStrings, dateStyleIndices)
            val sheet = buildSheetFromRawRows(sheetRef.name, rawRows)
            if (sheet != null) {
                parsedSheets.add(sheet)
            }
        }

        if (parsedSheets.isEmpty()) {
            throw SpreadsheetParseException.EmptyFile("All sheets in this .xlsx workbook are empty.")
        }
        return parsedSheets
    }

    private fun normalizeXlTargetPath(rawTarget: String): String {
        var clean = rawTarget.replace('\\', '/').trim()
        while (clean.startsWith("./")) clean = clean.removePrefix("./")
        clean = clean.trimStart('/')
        if (clean.startsWith("../")) clean = clean.removePrefix("../")
        return if (clean.startsWith("xl/", ignoreCase = true)) clean else "xl/$clean"
    }

    private fun localTag(parser: XmlPullParser): String =
        parser.name?.substringAfter(':').orEmpty()

    private data class SheetRef(val name: String, val relId: String)

    private fun parseWorkbookRels(bytes: ByteArray): Map<String, String> {
        val map = mutableMapOf<String, String>()
        val parser = newXmlParser(bytes)
        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            if (event == XmlPullParser.START_TAG && localTag(parser) == "Relationship") {
                val id = parser.getAttributeValue(null, "Id")
                val target = parser.getAttributeValue(null, "Target")
                if (!id.isNullOrBlank() && !target.isNullOrBlank()) {
                    map[id] = target
                }
            }
            event = parser.next()
        }
        return map
    }

    private fun parseWorkbookSheets(bytes: ByteArray): List<SheetRef> {
        val sheets = mutableListOf<SheetRef>()
        val parser = newXmlParser(bytes)
        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            if (event == XmlPullParser.START_TAG && localTag(parser) == "sheet") {
                val name = parser.getAttributeValue(null, "name") ?: "Sheet ${sheets.size + 1}"
                val relId = (0 until parser.attributeCount)
                    .firstOrNull {
                        val attrName = parser.getAttributeName(it)
                        attrName == "id" || attrName.endsWith(":id")
                    }
                    ?.let { parser.getAttributeValue(it) }
                    .orEmpty()
                sheets.add(SheetRef(name, relId))
            }
            event = parser.next()
        }
        return sheets
    }

    private fun parseSharedStrings(bytes: ByteArray): List<String> {
        val list = mutableListOf<String>()
        val parser = newXmlParser(bytes)
        var event = parser.eventType
        var inSi = false
        var inT = false
        val current = StringBuilder()

        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> {
                    when (localTag(parser)) {
                        "si" -> {
                            inSi = true
                            current.clear()
                        }
                        "t" -> if (inSi) inT = true
                    }
                }
                XmlPullParser.TEXT -> {
                    if (inSi && inT) {
                        current.append(parser.text.orEmpty())
                    }
                }
                XmlPullParser.END_TAG -> {
                    when (localTag(parser)) {
                        "t" -> inT = false
                        "si" -> {
                            list.add(current.toString())
                            inSi = false
                        }
                    }
                }
            }
            event = parser.next()
        }
        return list
    }

    private fun parseDateStyleIndices(bytes: ByteArray): Set<Int> {
        val builtInDateIds = setOf(14, 15, 16, 17, 18, 19, 20, 21, 22, 45, 46, 47)
        val customDateIds = mutableSetOf<Int>()
        val dateStyleIndices = mutableSetOf<Int>()

        val parser = newXmlParser(bytes)
        var event = parser.eventType
        var inCellXfs = false
        var xfIndex = 0

        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> {
                    when (localTag(parser)) {
                        "numFmt" -> {
                            val id = parser.getAttributeValue(null, "numFmtId")?.toIntOrNull()
                            val code = parser.getAttributeValue(null, "formatCode").orEmpty().lowercase(Locale.ROOT)
                            if (id != null && looksLikeDateFormatCode(code)) {
                                customDateIds.add(id)
                            }
                        }
                        "cellXfs" -> {
                            inCellXfs = true
                            xfIndex = 0
                        }
                        "xf" -> if (inCellXfs) {
                            val numFmtId = parser.getAttributeValue(null, "numFmtId")?.toIntOrNull()
                            if (numFmtId != null && (numFmtId in builtInDateIds || numFmtId in customDateIds)) {
                                dateStyleIndices.add(xfIndex)
                            }
                            xfIndex++
                        }
                    }
                }
                XmlPullParser.END_TAG -> {
                    if (localTag(parser) == "cellXfs") inCellXfs = false
                }
            }
            event = parser.next()
        }
        return dateStyleIndices
    }

    private fun looksLikeDateFormatCode(code: String): Boolean {
        val cleaned = code.replace(Regex("\\[[^]]*]"), "").replace(Regex("\"[^\"]*\""), "")
        return cleaned.contains('y') || cleaned.contains('d') ||
            (cleaned.contains('m') && (cleaned.contains('/') || cleaned.contains('-')))
    }

    private fun parseXlsxWorksheet(
        bytes: ByteArray,
        sharedStrings: List<String>,
        dateStyleIndices: Set<Int>
    ): List<List<String>> {
        val parser = newXmlParser(bytes)
        var event = parser.eventType
        val rows = mutableListOf<MutableList<String>>()
        var currentRow: MutableList<String>? = null
        var currentColIdx = 0
        var cellType = ""
        var cellStyle = -1
        var inV = false
        var inIsT = false
        val valueBuilder = StringBuilder()

        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> {
                    when (localTag(parser)) {
                        "row" -> {
                            currentRow = mutableListOf()
                            currentColIdx = 0
                        }
                        "c" -> {
                            val ref = parser.getAttributeValue(null, "r")
                            currentColIdx = if (!ref.isNullOrBlank()) {
                                columnIndexFromCellRef(ref)
                            } else {
                                currentRow?.size ?: 0
                            }
                            cellType = parser.getAttributeValue(null, "t").orEmpty()
                            cellStyle = parser.getAttributeValue(null, "s")?.toIntOrNull() ?: -1
                            valueBuilder.clear()
                        }
                        "v" -> inV = true
                        "t" -> if (cellType == "inlineStr") inIsT = true
                    }
                }
                XmlPullParser.TEXT -> {
                    if (inV || inIsT) {
                        valueBuilder.append(parser.text.orEmpty())
                    }
                }
                XmlPullParser.END_TAG -> {
                    when (localTag(parser)) {
                        "v" -> inV = false
                        "t" -> inIsT = false
                        "c" -> {
                            val raw = valueBuilder.toString().trim()
                            val resolved = when (cellType) {
                                "s" -> {
                                    val idx = raw.toIntOrNull()
                                    if (idx != null && idx in sharedStrings.indices) sharedStrings[idx] else ""
                                }
                                "b" -> if (raw == "1") "true" else if (raw == "0") "false" else raw
                                "inlineStr", "str", "e" -> raw
                                else -> {
                                    val num = raw.toDoubleOrNull()
                                    if (num != null && cellStyle in dateStyleIndices && num > 0 && num < 2958466) {
                                        excelSerialToIsoDate(num)
                                    } else {
                                        formatNumericCellString(raw)
                                    }
                                }
                            }
                            currentRow?.let { row ->
                                while (row.size <= currentColIdx) row.add("")
                                row[currentColIdx] = resolved.trim()
                            }
                        }
                        "row" -> {
                            currentRow?.let { rows.add(it) }
                            currentRow = null
                        }
                    }
                }
            }
            event = parser.next()
        }
        return rows
    }

    private fun columnIndexFromCellRef(ref: String): Int {
        var col = 0
        for (ch in ref) {
            if (ch in 'A'..'Z') {
                col = col * 26 + (ch - 'A' + 1)
            } else if (ch in 'a'..'z') {
                col = col * 26 + (ch - 'a' + 1)
            } else {
                break
            }
        }
        return (col - 1).coerceAtLeast(0)
    }

    private fun newXmlParser(bytes: ByteArray): XmlPullParser {
        val factory = XmlPullParserFactory.newInstance()
        factory.isNamespaceAware = false
        val parser = factory.newPullParser()
        parser.setInput(InputStreamReader(ByteArrayInputStream(bytes), StandardCharsets.UTF_8))
        return parser
    }

    // -------------------------------------------------------------------------
    // XLS PARSER (OLE2 Compound Document + BIFF8)
    // -------------------------------------------------------------------------
    private fun parseXls(bytes: ByteArray): List<ParsedSheet> {
        val stream = try {
            extractOle2WorkbookStream(bytes)
        } catch (e: SpreadsheetParseException) {
            throw e
        } catch (e: Exception) {
            throw SpreadsheetParseException.CorruptFile("Failed to read .xls container: ${e.message ?: "corrupt file"}.")
        }

        val buf = ByteBuffer.wrap(stream).order(ByteOrder.LITTLE_ENDIAN)
        val sheetsMeta = mutableListOf<Pair<String, Int>>() // name -> BOF offset
        val sharedStrings = mutableListOf<String>()
        val customDateFormats = mutableSetOf<Int>()
        val dateXfIndices = mutableSetOf<Int>()
        val builtInDateIds = setOf(14, 15, 16, 17, 18, 19, 20, 21, 22, 45, 46, 47)
        var xfCount = 0

        // First pass: globals (before first EOF)
        var pos = 0
        while (pos + 4 <= stream.size) {
            val recId = buf.getShort(pos).toInt() and 0xFFFF
            val recLen = buf.getShort(pos + 2).toInt() and 0xFFFF
            val dataStart = pos + 4
            if (dataStart + recLen > stream.size) break

            when (recId) {
                0x002F -> { // FILEPASS (encrypted)
                    throw SpreadsheetParseException.CorruptFile("This .xls file is password-protected / encrypted and cannot be read.")
                }
                0x0085 -> { // BOUNDSHEET
                    if (recLen >= 8) {
                        val bofOffset = buf.getInt(dataStart)
                        val sheetType = stream[dataStart + 5].toInt() and 0xFF
                        val nameLen = stream[dataStart + 6].toInt() and 0xFF
                        val flags = stream[dataStart + 7].toInt() and 0xFF
                        val isUnicode = (flags and 0x01) != 0
                        val nameStart = dataStart + 8
                        val name = readBiffStringBody(stream, nameStart, nameLen, isUnicode)
                        if (sheetType == 0x00) { // worksheet
                            sheetsMeta.add(name to bofOffset)
                        }
                    }
                }
                0x041E -> { // FORMAT
                    if (recLen >= 5) {
                        val fmtId = buf.getShort(dataStart).toInt() and 0xFFFF
                        val strLen = buf.getShort(dataStart + 2).toInt() and 0xFFFF
                        val flags = stream[dataStart + 4].toInt() and 0xFF
                        val code = readBiffStringBody(stream, dataStart + 5, strLen, (flags and 0x01) != 0)
                        if (looksLikeDateFormatCode(code.lowercase(Locale.ROOT))) {
                            customDateFormats.add(fmtId)
                        }
                    }
                }
                0x00E0 -> { // XF
                    if (recLen >= 4) {
                        val fmtId = buf.getShort(dataStart + 2).toInt() and 0xFFFF
                        if (fmtId in builtInDateIds || fmtId in customDateFormats) {
                            dateXfIndices.add(xfCount)
                        }
                        xfCount++
                    }
                }
                0x00FC -> { // SST
                    pos = parseBiff8Sst(stream, pos, sharedStrings)
                    continue
                }
                0x000A -> { // EOF of Workbook Globals
                    break
                }
            }
            pos = dataStart + recLen
        }

        if (sheetsMeta.isEmpty()) {
            throw SpreadsheetParseException.EmptyFile("No worksheets found in this .xls file.")
        }

        val parsedSheets = mutableListOf<ParsedSheet>()
        for ((name, startOffset) in sheetsMeta) {
            if (startOffset < 0 || startOffset >= stream.size) continue
            val cellMap = mutableMapOf<Int, MutableMap<Int, String>>()
            var maxRow = -1
            var p = startOffset
            var started = false

            while (p + 4 <= stream.size) {
                val recId = buf.getShort(p).toInt() and 0xFFFF
                val recLen = buf.getShort(p + 2).toInt() and 0xFFFF
                val d = p + 4
                if (d + recLen > stream.size) break

                when (recId) {
                    0x0809 -> { // BOF
                        if (started) break
                        started = true
                    }
                    0x000A -> { // EOF
                        break
                    }
                    0x00FD -> { // LABELSST
                        if (recLen >= 10) {
                            val r = buf.getShort(d).toInt() and 0xFFFF
                            val c = buf.getShort(d + 2).toInt() and 0xFFFF
                            val sstIdx = buf.getInt(d + 6)
                            val value = sharedStrings.getOrElse(sstIdx) { "" }
                            cellMap.getOrPut(r) { mutableMapOf() }[c] = value
                            if (r > maxRow) maxRow = r
                        }
                    }
                    0x0204 -> { // LABEL
                        if (recLen >= 8) {
                            val r = buf.getShort(d).toInt() and 0xFFFF
                            val c = buf.getShort(d + 2).toInt() and 0xFFFF
                            val len = buf.getShort(d + 6).toInt() and 0xFFFF
                            val flags = if (recLen > 8) stream[d + 8].toInt() and 0xFF else 0
                            val value = readBiffStringBody(stream, d + 9, len, (flags and 0x01) != 0)
                            cellMap.getOrPut(r) { mutableMapOf() }[c] = value
                            if (r > maxRow) maxRow = r
                        }
                    }
                    0x0203 -> { // NUMBER
                        if (recLen >= 14) {
                            val r = buf.getShort(d).toInt() and 0xFFFF
                            val c = buf.getShort(d + 2).toInt() and 0xFFFF
                            val xf = buf.getShort(d + 4).toInt() and 0xFFFF
                            val num = buf.getDouble(d + 6)
                            val value = formatXlsNumber(num, xf in dateXfIndices)
                            cellMap.getOrPut(r) { mutableMapOf() }[c] = value
                            if (r > maxRow) maxRow = r
                        }
                    }
                    0x027E -> { // RK
                        if (recLen >= 10) {
                            val r = buf.getShort(d).toInt() and 0xFFFF
                            val c = buf.getShort(d + 2).toInt() and 0xFFFF
                            val xf = buf.getShort(d + 4).toInt() and 0xFFFF
                            val rk = buf.getInt(d + 6)
                            val num = decodeRkNumber(rk)
                            val value = formatXlsNumber(num, xf in dateXfIndices)
                            cellMap.getOrPut(r) { mutableMapOf() }[c] = value
                            if (r > maxRow) maxRow = r
                        }
                    }
                    0x00BD -> { // MULRK
                        if (recLen >= 10) {
                            val r = buf.getShort(d).toInt() and 0xFFFF
                            val firstCol = buf.getShort(d + 2).toInt() and 0xFFFF
                            val count = (recLen - 6) / 6
                            val rowMap = cellMap.getOrPut(r) { mutableMapOf() }
                            for (idx in 0 until count) {
                                val xf = buf.getShort(d + 4 + idx * 6).toInt() and 0xFFFF
                                val rk = buf.getInt(d + 6 + idx * 6)
                                rowMap[firstCol + idx] = formatXlsNumber(decodeRkNumber(rk), xf in dateXfIndices)
                            }
                            if (r > maxRow) maxRow = r
                        }
                    }
                    0x0205 -> { // BOOLERR
                        if (recLen >= 8) {
                            val r = buf.getShort(d).toInt() and 0xFFFF
                            val c = buf.getShort(d + 2).toInt() and 0xFFFF
                            val isErr = (stream[d + 7].toInt() and 0xFF) != 0
                            val v = stream[d + 6].toInt() and 0xFF
                            val textVal = if (isErr) "" else if (v != 0) "true" else "false"
                            cellMap.getOrPut(r) { mutableMapOf() }[c] = textVal
                            if (r > maxRow) maxRow = r
                        }
                    }
                    0x0006 -> { // FORMULA (cached numeric/bool value)
                        if (recLen >= 22) {
                            val r = buf.getShort(d).toInt() and 0xFFFF
                            val c = buf.getShort(d + 2).toInt() and 0xFFFF
                            val xf = buf.getShort(d + 4).toInt() and 0xFFFF
                            val marker1 = stream[d + 12].toInt() and 0xFF
                            val marker2 = stream[d + 13].toInt() and 0xFF
                            if (marker1 == 0xFF && marker2 == 0xFF) {
                                val kind = stream[d + 6].toInt() and 0xFF
                                if (kind == 1) {
                                    val b = (stream[d + 8].toInt() and 0xFF) != 0
                                    cellMap.getOrPut(r) { mutableMapOf() }[c] = b.toString()
                                }
                            } else {
                                val num = buf.getDouble(d + 6)
                                if (!num.isNaN()) {
                                    cellMap.getOrPut(r) { mutableMapOf() }[c] = formatXlsNumber(num, xf in dateXfIndices)
                                }
                            }
                            if (r > maxRow) maxRow = r
                        }
                    }
                }
                p = d + recLen
            }

            if (maxRow >= 0) {
                val rawRows = (0..maxRow).map { rIdx ->
                    val rowMap = cellMap[rIdx] ?: emptyMap()
                    val maxCol = rowMap.keys.maxOrNull() ?: -1
                    if (maxCol < 0) emptyList() else (0..maxCol).map { cIdx -> rowMap[cIdx].orEmpty().trim() }
                }
                buildSheetFromRawRows(name, rawRows)?.let { parsedSheets.add(it) }
            }
        }

        if (parsedSheets.isEmpty()) {
            throw SpreadsheetParseException.EmptyFile("All worksheets in this .xls file are empty.")
        }
        return parsedSheets
    }

    private fun extractOle2WorkbookStream(bytes: ByteArray): ByteArray {
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val sectorShift = buf.getShort(30).toInt() and 0xFFFF
        val sectorSize = 1 shl sectorShift
        val miniSectorShift = buf.getShort(32).toInt() and 0xFFFF
        val miniSectorSize = 1 shl miniSectorShift
        val firstDirSector = buf.getInt(48)
        val miniCutoff = buf.getInt(56)
        val firstMiniFatSector = buf.getInt(60)
        val difatCount = buf.getInt(72)
        val firstDifatSector = buf.getInt(68)

        fun sectorOffset(sector: Int): Int = (sector + 1) * sectorSize

        val fatSectors = mutableListOf<Int>()
        for (i in 0 until 109) {
            val s = buf.getInt(76 + i * 4)
            if (s >= 0) fatSectors.add(s)
        }
        var difatSec = firstDifatSector
        var remainingDifat = difatCount
        val entriesPerDifat = (sectorSize / 4) - 1
        while (difatSec >= 0 && remainingDifat > 0) {
            val off = sectorOffset(difatSec)
            if (off + sectorSize > bytes.size) break
            for (i in 0 until entriesPerDifat) {
                val s = buf.getInt(off + i * 4)
                if (s >= 0) fatSectors.add(s)
            }
            difatSec = buf.getInt(off + entriesPerDifat * 4)
            remainingDifat--
        }

        val fat = IntArray(fatSectors.size * (sectorSize / 4)) { -1 }
        for ((idx, fSec) in fatSectors.withIndex()) {
            val off = sectorOffset(fSec)
            if (off + sectorSize > bytes.size) continue
            for (j in 0 until sectorSize / 4) {
                fat[idx * (sectorSize / 4) + j] = buf.getInt(off + j * 4)
            }
        }

        fun readChain(startSector: Int, sizeLimit: Int? = null): ByteArray {
            val out = mutableListOf<Byte>()
            var cur = startSector
            val visited = HashSet<Int>()
            while (cur >= 0 && cur < fat.size && visited.add(cur)) {
                val off = sectorOffset(cur)
                if (off + sectorSize > bytes.size) break
                for (b in off until off + sectorSize) {
                    out.add(bytes[b])
                    if (sizeLimit != null && out.size >= sizeLimit) {
                        return out.toByteArray()
                    }
                }
                cur = fat[cur]
            }
            val arr = out.toByteArray()
            return if (sizeLimit != null && arr.size > sizeLimit) arr.copyOf(sizeLimit) else arr
        }

        val dirStream = readChain(firstDirSector)
        var rootStartSector = -1
        var rootSize = 0
        var wbStartSector = -1
        var wbSize = 0

        var dirOff = 0
        while (dirOff + 128 <= dirStream.size) {
            val dirBuf = ByteBuffer.wrap(dirStream, dirOff, 128).order(ByteOrder.LITTLE_ENDIAN)
            val nameByteLen = dirBuf.getShort(64).toInt() and 0xFFFF
            val objType = dirStream[dirOff + 66].toInt() and 0xFF
            if (objType != 0 && nameByteLen >= 2 && nameByteLen <= 64) {
                val name = String(dirStream, dirOff, nameByteLen - 2, StandardCharsets.UTF_16LE)
                val startSec = dirBuf.getInt(116)
                val sizeLow = dirBuf.getInt(120)
                if (objType == 5) {
                    rootStartSector = startSec
                    rootSize = sizeLow
                } else if (name.equals("Workbook", ignoreCase = true) || name.equals("Book", ignoreCase = true)) {
                    wbStartSector = startSec
                    wbSize = sizeLow
                }
            }
            dirOff += 128
        }

        if (wbStartSector < 0 || wbSize <= 0) {
            throw SpreadsheetParseException.CorruptFile("No Workbook stream found inside .xls file.")
        }

        return if (wbSize >= miniCutoff || firstMiniFatSector < 0 || rootStartSector < 0) {
            readChain(wbStartSector, wbSize)
        } else {
            val miniStream = readChain(rootStartSector, rootSize)
            val miniFatBytes = readChain(firstMiniFatSector)
            val miniFatBuf = ByteBuffer.wrap(miniFatBytes).order(ByteOrder.LITTLE_ENDIAN)
            val miniFatCount = miniFatBytes.size / 4
            val out = ByteArray(wbSize)
            var copied = 0
            var cur = wbStartSector
            val visited = HashSet<Int>()
            while (cur >= 0 && cur < miniFatCount && copied < wbSize && visited.add(cur)) {
                val srcOff = cur * miniSectorSize
                val toCopy = minOf(miniSectorSize, wbSize - copied, miniStream.size - srcOff)
                if (toCopy <= 0) break
                System.arraycopy(miniStream, srcOff, out, copied, toCopy)
                copied += toCopy
                cur = miniFatBuf.getInt(cur * 4)
            }
            out
        }
    }

    private fun parseBiff8Sst(stream: ByteArray, startPos: Int, out: MutableList<String>): Int {
        val buf = ByteBuffer.wrap(stream).order(ByteOrder.LITTLE_ENDIAN)
        var pos = startPos
        var recLen = buf.getShort(pos + 2).toInt() and 0xFFFF
        var recEnd = pos + 4 + recLen
        if (recEnd > stream.size || recLen < 8) return pos + 4 + recLen

        val totalUnique = buf.getInt(pos + 8)
        var cursor = pos + 12

        fun advanceToContinue(): Boolean {
            if (cursor < recEnd) return true
            if (recEnd + 4 > stream.size) return false
            val nextId = buf.getShort(recEnd).toInt() and 0xFFFF
            if (nextId != 0x003C) return false
            recLen = buf.getShort(recEnd + 2).toInt() and 0xFFFF
            pos = recEnd
            cursor = recEnd + 4
            recEnd = cursor + recLen
            return recEnd <= stream.size
        }

        fun readUByte(): Int {
            if (!advanceToContinue()) return 0
            return stream[cursor++].toInt() and 0xFF
        }

        fun readUShort(): Int {
            val lo = readUByte()
            val hi = readUByte()
            return lo or (hi shl 8)
        }

        fun readInt(): Int {
            val b0 = readUByte()
            val b1 = readUByte()
            val b2 = readUByte()
            val b3 = readUByte()
            return b0 or (b1 shl 8) or (b2 shl 16) or (b3 shl 24)
        }

        for (i in 0 until totalUnique) {
            if (!advanceToContinue()) break
            val charCount = readUShort()
            var flags = readUByte()
            var isUnicode = (flags and 0x01) != 0
            val hasRich = (flags and 0x08) != 0
            val hasExt = (flags and 0x04) != 0
            val richRuns = if (hasRich) readUShort() else 0
            val extLen = if (hasExt) readInt() else 0

            val sb = StringBuilder(charCount)
            var charsLeft = charCount
            while (charsLeft > 0) {
                if (cursor >= recEnd) {
                    if (!advanceToContinue()) break
                    // First byte of CONTINUE within a string indicates new encoding flag!
                    val contFlags = stream[cursor++].toInt() and 0xFF
                    isUnicode = (contFlags and 0x01) != 0
                }
                val availBytes = recEnd - cursor
                val bytesPerChar = if (isUnicode) 2 else 1
                val chunkChars = minOf(charsLeft, availBytes / bytesPerChar)
                if (chunkChars <= 0) break
                if (isUnicode) {
                    sb.append(String(stream, cursor, chunkChars * 2, StandardCharsets.UTF_16LE))
                } else {
                    sb.append(String(stream, cursor, chunkChars, StandardCharsets.ISO_8859_1))
                }
                cursor += chunkChars * bytesPerChar
                charsLeft -= chunkChars
            }

            var skipBytes = richRuns * 4 + extLen
            while (skipBytes > 0) {
                if (!advanceToContinue()) break
                val take = minOf(skipBytes, recEnd - cursor)
                cursor += take
                skipBytes -= take
            }

            out.add(sb.toString().trim())
        }

        return recEnd
    }

    private fun readBiffStringBody(stream: ByteArray, offset: Int, charCount: Int, isUnicode: Boolean): String {
        if (charCount <= 0 || offset >= stream.size) return ""
        val byteLen = if (isUnicode) charCount * 2 else charCount
        val safeLen = minOf(byteLen, stream.size - offset)
        return if (isUnicode) {
            String(stream, offset, safeLen - (safeLen % 2), StandardCharsets.UTF_16LE).trim()
        } else {
            String(stream, offset, safeLen, StandardCharsets.ISO_8859_1).trim()
        }
    }

    private fun decodeRkNumber(rk: Int): Double {
        val isDiv100 = (rk and 0x01) != 0
        val isInt = (rk and 0x02) != 0
        val raw = if (isInt) {
            (rk shr 2).toDouble()
        } else {
            val highBits = (rk and -4).toLong() shl 32
            java.lang.Double.longBitsToDouble(highBits)
        }
        return if (isDiv100) raw / 100.0 else raw
    }

    private fun formatXlsNumber(num: Double, isDate: Boolean): String {
        if (isDate && num > 0 && num < 2958466) {
            return excelSerialToIsoDate(num)
        }
        return if (num % 1.0 == 0.0 && kotlin.math.abs(num) < 1e15) {
            num.toLong().toString()
        } else {
            num.toString()
        }
    }

    // -------------------------------------------------------------------------
    // SHARED HELPERS
    // -------------------------------------------------------------------------
    private fun buildSheetFromRawRows(name: String, rawRows: List<List<String>>): ParsedSheet? {
        val firstNonEmptyIdx = rawRows.indexOfFirst { row -> row.any { it.isNotBlank() } }
        if (firstNonEmptyIdx == -1) return null

        val headers = normalizeHeaders(rawRows[firstNonEmptyIdx])
        if (headers.isEmpty()) return null

        val colCount = headers.size
        val dataRows = rawRows.drop(firstNonEmptyIdx + 1).map { normalizeRowWidth(it, colCount) }
        return ParsedSheet(name = name, headers = headers, rows = dataRows)
    }

    private fun normalizeHeaders(raw: List<String>): List<String> {
        val lastNonEmpty = raw.indexOfLast { it.isNotBlank() }
        if (lastNonEmpty == -1) return emptyList()
        val seen = mutableMapOf<String, Int>()
        return raw.subList(0, lastNonEmpty + 1).mapIndexed { idx, h ->
            val base = h.trim().ifBlank { "Column_${idx + 1}" }
            val count = seen.getOrDefault(base, 0)
            seen[base] = count + 1
            if (count == 0) base else "${base}_${count + 1}"
        }
    }

    private fun normalizeRowWidth(row: List<String>, colCount: Int): List<String> {
        return List(colCount) { idx ->
            row.getOrNull(idx)?.trim().orEmpty()
        }
    }

    private fun formatNumericCellString(raw: String): String {
        val d = raw.toDoubleOrNull() ?: return raw
        return if (d % 1.0 == 0.0 && kotlin.math.abs(d) < 1e15 && !raw.contains('.')) {
            raw
        } else {
            raw
        }
    }

    private fun excelSerialToIsoDate(serial: Double): String {
        return try {
            val wholeDays = serial.toInt()
            val cal = Calendar.getInstance(TimeZone.getTimeZone("UTC"))
            cal.set(1899, Calendar.DECEMBER, 30, 0, 0, 0)
            cal.set(Calendar.MILLISECOND, 0)
            cal.add(Calendar.DAY_OF_YEAR, wholeDays)
            val sdf = SimpleDateFormat("yyyy-MM-dd", Locale.US)
            sdf.timeZone = TimeZone.getTimeZone("UTC")
            sdf.format(cal.time)
        } catch (_: Exception) {
            serial.toString()
        }
    }
}
