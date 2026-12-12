package com.example.data

import java.util.Locale

object PiiMasker {

    private val EMAIL_REGEX = Regex(
        """[A-Za-z0-9._%+\-]+@[A-Za-z0-9.\-]+\.[A-Za-z]{2,}"""
    )

    private val PHONE_REGEX = Regex(
        """(?<!\d)(?:\+?\d{1,3}[\s.\-]?)?(?:\(?\d{3}\)?[\s.\-]?)?\d{3}[\s.\-]?\d{4}(?!\d)"""
    )

    private val NAME_COLUMN_KEYWORDS = listOf(
        "name", "full_name", "fullname", "first_name", "firstname",
        "last_name", "lastname", "customer_name", "client_name",
        "employee_name", "user_name", "username", "contact_name", "person"
    )

    private val EMAIL_COLUMN_KEYWORDS = listOf("email", "e-mail", "mail")
    private val PHONE_COLUMN_KEYWORDS = listOf("phone", "mobile", "cell", "tel", "telephone", "fax")

    data class MaskingOutcome(
        val maskedRows: List<Map<String, String>>,
        val maskedFieldsCount: Int
    )

    fun maskSampleRows(
        headers: List<String>,
        sampleRows: List<List<String>>
    ): MaskingOutcome {
        var maskedCount = 0

        val colMaskKinds = headers.map { header ->
            val lower = header.lowercase(Locale.ROOT).replace(" ", "_")
            when {
                EMAIL_COLUMN_KEYWORDS.any { lower == it || lower.contains(it) } -> ColumnPiiType.EMAIL
                PHONE_COLUMN_KEYWORDS.any { lower == it || lower.contains(it) } -> ColumnPiiType.PHONE
                isLikelyNameColumn(lower) -> ColumnPiiType.NAME
                else -> ColumnPiiType.NONE
            }
        }

        val maskedRows = sampleRows.map { row ->
            val rowMap = LinkedHashMap<String, String>(headers.size)
            for (i in headers.indices) {
                val raw = row.getOrNull(i).orEmpty()
                if (raw.isBlank()) {
                    rowMap[headers[i]] = ""
                    continue
                }
                val (maskedValue, didMask) = maskCell(raw, colMaskKinds[i])
                if (didMask) maskedCount++
                rowMap[headers[i]] = maskedValue
            }
            rowMap
        }

        return MaskingOutcome(maskedRows, maskedCount)
    }

    private fun isLikelyNameColumn(normalizedHeader: String): Boolean {
        if (normalizedHeader in NAME_COLUMN_KEYWORDS) return true
        // Avoid masking product_name, company_name, city_name, category_name unless clearly personal
        val personalPrefixes = listOf("first", "last", "full", "customer", "client", "user", "patient", "student", "employee", "owner", "contact", "member", "author", "driver")
        if (normalizedHeader.endsWith("_name") || normalizedHeader.endsWith("name")) {
            return personalPrefixes.any { normalizedHeader.startsWith(it) } || normalizedHeader == "name"
        }
        return false
    }

    private enum class ColumnPiiType { NONE, NAME, EMAIL, PHONE }

    private fun maskCell(value: String, columnPiiType: ColumnPiiType): Pair<String, Boolean> {
        var current = value
        var changed = false

        if (EMAIL_REGEX.containsMatchIn(current)) {
            current = EMAIL_REGEX.replace(current, "[MASKED_EMAIL]")
            changed = true
        }
        if (PHONE_REGEX.containsMatchIn(current)) {
            current = PHONE_REGEX.replace(current, "[MASKED_PHONE]")
            changed = true
        }

        when (columnPiiType) {
            ColumnPiiType.EMAIL -> if (!current.contains("[MASKED_EMAIL]")) {
                current = "[MASKED_EMAIL]"
                changed = true
            }
            ColumnPiiType.PHONE -> if (!current.contains("[MASKED_PHONE]")) {
                current = "[MASKED_PHONE]"
                changed = true
            }
            ColumnPiiType.NAME -> {
                current = "[MASKED_NAME]"
                changed = true
            }
            ColumnPiiType.NONE -> Unit
        }

        return current to changed
    }
}
