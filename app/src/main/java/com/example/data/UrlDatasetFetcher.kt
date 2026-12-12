package com.example.data

import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.Locale

data class FetchedDataset(
    val fileName: String,
    val bytes: ByteArray,
    val contentType: String?
)

object UrlDatasetFetcher {

    private const val MAX_BYTES = 25 * 1024 * 1024
    private const val MAX_REDIRECTS = 5

    private val GOOGLE_SHEETS_REGEX = Regex("""^/spreadsheets/d/([a-zA-Z0-9_-]+)(?:/.*)?$""")
    private val GITHUB_BLOB_REGEX = Regex("""^/([^/]+)/([^/]+)/blob/(.+)$""")
    private val CONTENT_DISPOSITION_UTF8 = Regex("""filename\*\s*=\s*UTF-8''([^;]+)""", RegexOption.IGNORE_CASE)
    private val CONTENT_DISPOSITION_PLAIN = Regex("""filename\s*=\s*"?([^";]+)"?""", RegexOption.IGNORE_CASE)

    fun normalizeDatasetUrl(rawInput: String): String {
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) {
            throw SpreadsheetParseException.UnsupportedFormat("Please enter a web URL to import.")
        }
        val withScheme = when {
            trimmed.startsWith("https://", ignoreCase = true) ||
                trimmed.startsWith("http://", ignoreCase = true) -> trimmed
            !trimmed.contains("://") && trimmed.contains('.') && !trimmed.contains(' ') -> "https://$trimmed"
            else -> throw SpreadsheetParseException.UnsupportedFormat(
                "Invalid web link. Please use an https:// or http:// URL."
            )
        }

        val uri = try {
            URI(withScheme)
        } catch (_: Exception) {
            throw SpreadsheetParseException.UnsupportedFormat("The entered web link is not a valid URL.")
        }

        val scheme = uri.scheme?.lowercase(Locale.ROOT)
        if (scheme != "http" && scheme != "https") {
            throw SpreadsheetParseException.UnsupportedFormat("Only http:// and https:// web links are supported.")
        }
        val host = uri.host?.lowercase(Locale.ROOT)
            ?: throw SpreadsheetParseException.UnsupportedFormat("The entered web link is missing a host name.")
        val path = uri.path.orEmpty()

        // Convert standard Google Sheets edit/view links into direct XLSX export links
        if (host == "docs.google.com" && !path.endsWith("/export") && !path.contains("/pub")) {
            val match = GOOGLE_SHEETS_REGEX.matchEntire(path)
            if (match != null) {
                val sheetId = match.groupValues[1]
                return "https://docs.google.com/spreadsheets/d/$sheetId/export?format=xlsx"
            }
        }

        // Convert GitHub web blob URLs into raw file URLs
        if (host == "github.com") {
            val match = GITHUB_BLOB_REGEX.matchEntire(path)
            if (match != null) {
                val (owner, repo, rest) = match.destructured
                return "https://raw.githubusercontent.com/$owner/$repo/$rest"
            }
        }

        return withScheme
    }

    fun fetch(rawInput: String): FetchedDataset {
        var currentUrl = normalizeDatasetUrl(rawInput)
        var redirects = 0

        while (true) {
            val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = 15_000
                readTimeout = 20_000
                requestMethod = "GET"
                setRequestProperty("User-Agent", "InsightPilot-Android/1.0")
                setRequestProperty("Accept", "text/csv,application/vnd.openxmlformats-officedocument.spreadsheetml.sheet,application/vnd.ms-excel,*/*")
            }

            try {
                val status = conn.responseCode
                if (status in listOf(301, 302, 303, 307, 308)) {
                    val location = conn.getHeaderField("Location")
                        ?: throw SpreadsheetParseException.CorruptFile("Redirect missing target URL (HTTP $status).")
                    if (redirects >= MAX_REDIRECTS) {
                        throw SpreadsheetParseException.CorruptFile("Too many redirects while fetching the web link.")
                    }
                    currentUrl = URI(currentUrl).resolve(location).toString()
                    redirects++
                    continue
                }

                if (status >= 400) {
                    throw SpreadsheetParseException.CorruptFile(
                        "Unable to download dataset (HTTP $status). Ensure the link is public and does not require sign-in."
                    )
                }

                val contentType = conn.contentType
                val disposition = conn.getHeaderField("Content-Disposition")
                val bytes = conn.inputStream.use { input ->
                    val out = ByteArrayOutputStream()
                    val buf = ByteArray(8192)
                    var total = 0
                    while (true) {
                        val read = input.read(buf)
                        if (read == -1) break
                        total += read
                        if (total > MAX_BYTES) {
                            throw SpreadsheetParseException.CorruptFile(
                                "Remote file exceeds the 25 MB limit. Please upload a smaller dataset."
                            )
                        }
                        out.write(buf, 0, read)
                    }
                    out.toByteArray()
                }

                if (bytes.isEmpty()) {
                    throw SpreadsheetParseException.EmptyFile("The downloaded file is empty (0 bytes).")
                }

                if (looksLikeHtmlPage(bytes, contentType)) {
                    throw SpreadsheetParseException.UnsupportedFormat(
                        "The web link returned an HTML webpage instead of a CSV or Excel file. Use a direct raw file URL or a publicly shared Google Sheet."
                    )
                }

                val fileName = resolveFileName(currentUrl, disposition, contentType)
                return FetchedDataset(
                    fileName = fileName,
                    bytes = bytes,
                    contentType = contentType
                )
            } finally {
                conn.disconnect()
            }
        }
    }

    private fun looksLikeHtmlPage(bytes: ByteArray, contentType: String?): Boolean {
        val isZip = bytes.size >= 2 && bytes[0] == 0x50.toByte() && bytes[1] == 0x4B.toByte()
        if (isZip) return false
        val mime = contentType?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT).orEmpty()
        val head = String(bytes, 0, minOf(bytes.size, 512), StandardCharsets.UTF_8)
            .trimStart()
            .lowercase(Locale.ROOT)
        if (head.startsWith("<!doctype html") || head.startsWith("<html")) {
            return true
        }
        return mime == "text/html" && head.startsWith("<")
    }

    private fun resolveFileName(urlString: String, disposition: String?, contentType: String?): String {
        if (!disposition.isNullOrBlank()) {
            CONTENT_DISPOSITION_UTF8.find(disposition)?.let { m ->
                val decoded = URLDecoder.decode(m.groupValues[1].trim(), StandardCharsets.UTF_8.name())
                if (decoded.isNotBlank()) return decoded
            }
            CONTENT_DISPOSITION_PLAIN.find(disposition)?.let { m ->
                val plain = m.groupValues[1].trim()
                if (plain.isNotBlank()) return plain
            }
        }

        val pathName = try {
            URI(urlString).path?.substringAfterLast('/')?.takeIf { it.isNotBlank() && it.contains('.') }
        } catch (_: Exception) {
            null
        }
        if (pathName != null) return pathName

        val mime = contentType?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT).orEmpty()
        return when {
            mime.contains("spreadsheetml") -> "web_dataset.xlsx"
            mime == "application/vnd.ms-excel" -> "web_dataset.xls"
            else -> "web_dataset.csv"
        }
    }
}
