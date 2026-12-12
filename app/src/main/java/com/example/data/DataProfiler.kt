package com.example.data

import com.example.domain.CategoryFrequency
import com.example.domain.ColumnDataType
import com.example.domain.ColumnProfile
import com.example.domain.CorrelatedPair
import com.example.domain.DatasetProfile
import com.example.domain.FileFormat
import com.example.domain.HealthScoreBreakdown
import com.example.domain.HistogramBin
import com.example.domain.NumericStats
import com.example.domain.ParsedSheet
import com.example.domain.QualityCategory
import com.example.domain.QualityIssue
import com.example.domain.QualitySeverity
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.sqrt

object DataProfiler {

    private val MISSING_TOKENS = setOf("", "null", "na", "n/a", "nan", "none", "#n/a", "#na")
    private val BOOLEAN_TRUE = setOf("true", "yes", "y", "1", "t")
    private val BOOLEAN_FALSE = setOf("false", "no", "n", "0", "f")
    private val DATE_REGEXES = listOf(
        Regex("""^\d{4}[-/]\d{1,2}[-/]\d{1,2}(?:[T\s]\d{1,2}:\d{2}(?::\d{2})?)?.*$"""),
        Regex("""^\d{1,2}[-/]\d{1,2}[-/]\d{2,4}(?:\s+\d{1,2}:\d{2}(?::\d{2})?)?$"""),
        Regex("""^(?:Jan|Feb|Mar|Apr|May|Jun|Jul|Aug|Sep|Oct|Nov|Dec)[a-z]*\s+\d{1,2},?\s+\d{4}$""", RegexOption.IGNORE_CASE)
    )
    private val ID_NAME_HINT_REGEX = Regex("""(^id$|_id$|^.*id$|uuid|guid|account_no|customer_no|record_id|ssn|key$)""", RegexOption.IGNORE_CASE)

    fun profile(
        fileName: String,
        format: FileFormat,
        sheet: ParsedSheet
    ): DatasetProfile {
        val headers = sheet.headers
        val rows = sheet.rows
        val rowCount = rows.size
        val colCount = headers.size

        val completelyEmptyRowCount = rows.count { row ->
            row.all { isMissing(it) }
        }
        val nonEmptyRows = rows.filter { row -> row.any { !isMissing(it) } }
        val nonEmptyRowCount = nonEmptyRows.size

        // Duplicate row detection across non-empty rows (or all rows if none)
        val duplicateRowCount = if (nonEmptyRows.isNotEmpty()) {
            val seen = HashSet<List<String>>(nonEmptyRows.size)
            var dupes = 0
            for (r in nonEmptyRows) {
                val normalized = r.map { it.trim() }
                if (!seen.add(normalized)) dupes++
            }
            dupes
        } else {
            0
        }
        val duplicateRowRate = if (nonEmptyRowCount > 0) {
            duplicateRowCount.toDouble() / nonEmptyRowCount
        } else 0.0

        val numericColumnValues = mutableMapOf<Int, List<Double?>>()
        val columnProfiles = mutableListOf<ColumnProfile>()

        for (colIdx in headers.indices) {
            val colName = headers[colIdx]
            val colValues = rows.map { it.getOrNull(colIdx)?.trim().orEmpty() }
            val nonMissing = colValues.filter { !isMissing(it) }
            val missingCount = rowCount - nonMissing.size
            val missingRate = if (rowCount > 0) missingCount.toDouble() / rowCount else 1.0

            val uniqueSet = nonMissing.toSet()
            val uniqueCount = uniqueSet.size
            val uniqueRate = if (nonMissing.isNotEmpty()) uniqueCount.toDouble() / nonMissing.size else 0.0

            val dataType = inferColumnType(nonMissing)
            val isConstant = nonMissing.isNotEmpty() && uniqueCount <= 1

            val parsedNumbers: List<Double?>? = if (
                dataType == ColumnDataType.NUMERIC_INT || dataType == ColumnDataType.NUMERIC_DECIMAL
            ) {
                colValues.map { raw -> if (isMissing(raw)) null else parseCleanNumber(raw) }
            } else null

            if (parsedNumbers != null) {
                numericColumnValues[colIdx] = parsedNumbers
            }

            val numericStats = parsedNumbers?.let { list ->
                computeNumericStats(list.filterNotNull())
            }

            val valueCounts = nonMissing.groupingBy { it }.eachCount()
            val topValues = valueCounts.entries
                .sortedByDescending { it.value }
                .take(6)
                .map { (v, c) ->
                    CategoryFrequency(
                        value = v,
                        count = c,
                        percentage = if (nonMissing.isNotEmpty()) (c.toDouble() / nonMissing.size) * 100.0 else 0.0
                    )
                }

            val isIdCandidate = detectIdCandidate(
                colName = colName,
                dataType = dataType,
                nonMissingCount = nonMissing.size,
                uniqueRate = uniqueRate
            )

            // Class imbalance for low-cardinality categorical/boolean columns
            var isImbalanced = false
            var minorityLabel: String? = null
            var minorityRate: Double? = null
            if (!isIdCandidate &&
                (dataType == ColumnDataType.CATEGORICAL || dataType == ColumnDataType.BOOLEAN) &&
                uniqueCount in 2..12 &&
                nonMissing.size >= 10
            ) {
                val sortedCounts = valueCounts.entries.sortedBy { it.value }
                val minEntry = sortedCounts.first()
                val maxEntry = sortedCounts.last()
                val minPct = minEntry.value.toDouble() / nonMissing.size
                val ratio = maxEntry.value.toDouble() / minEntry.value.coerceAtLeast(1)
                if (minPct < 0.20 || ratio >= 4.0) {
                    isImbalanced = true
                    minorityLabel = minEntry.key
                    minorityRate = minPct
                }
            }

            columnProfiles.add(
                ColumnProfile(
                    name = colName,
                    index = colIdx,
                    dataType = dataType,
                    totalCount = rowCount,
                    missingCount = missingCount,
                    missingRate = missingRate,
                    uniqueCount = uniqueCount,
                    uniqueRate = uniqueRate,
                    isIdCandidate = isIdCandidate,
                    isConstant = isConstant,
                    isImbalanced = isImbalanced,
                    minorityClassLabel = minorityLabel,
                    minorityClassRate = minorityRate,
                    numericStats = numericStats,
                    topValues = topValues,
                    sampleValues = nonMissing.distinct().take(5)
                )
            )
        }

        val totalCells = rowCount * colCount
        val totalMissingCells = columnProfiles.sumOf { it.missingCount }
        val overallMissingRate = if (totalCells > 0) totalMissingCells.toDouble() / totalCells else 1.0

        // Pairwise Pearson correlations for non-ID numeric columns (up to 25 numeric cols)
        val candidateNumericCols = columnProfiles
            .filter { !it.isIdCandidate && !it.isConstant && (it.dataType == ColumnDataType.NUMERIC_INT || it.dataType == ColumnDataType.NUMERIC_DECIMAL) }
            .take(25)

        val correlatedPairs = mutableListOf<CorrelatedPair>()
        for (i in candidateNumericCols.indices) {
            for (j in i + 1 until candidateNumericCols.size) {
                val colA = candidateNumericCols[i]
                val colB = candidateNumericCols[j]
                val valsA = numericColumnValues[colA.index] ?: continue
                val valsB = numericColumnValues[colB.index] ?: continue
                val r = pearsonCorrelation(valsA, valsB)
                if (r != null && abs(r) >= 0.75) {
                    correlatedPairs.add(CorrelatedPair(colA.name, colB.name, r))
                }
            }
        }
        correlatedPairs.sortByDescending { abs(it.pearsonR) }

        val qualityIssues = buildQualityIssues(
            rowCount = rowCount,
            nonEmptyRowCount = nonEmptyRowCount,
            completelyEmptyRowCount = completelyEmptyRowCount,
            duplicateRowCount = duplicateRowCount,
            duplicateRowRate = duplicateRowRate,
            columnProfiles = columnProfiles,
            correlatedPairs = correlatedPairs
        )

        val healthScore = computeHealthScore(
            rowCount = rowCount,
            nonEmptyRowCount = nonEmptyRowCount,
            overallMissingRate = overallMissingRate,
            duplicateRowRate = duplicateRowRate,
            columnProfiles = columnProfiles,
            correlatedPairs = correlatedPairs
        )

        val representativeRows = nonEmptyRows.take(6)
        val maskingOutcome = PiiMasker.maskSampleRows(headers, representativeRows)

        return DatasetProfile(
            fileName = fileName,
            sheetName = sheet.name,
            format = format,
            rowCount = rowCount,
            nonEmptyRowCount = nonEmptyRowCount,
            columnCount = colCount,
            duplicateRowCount = duplicateRowCount,
            duplicateRowRate = duplicateRowRate,
            completelyEmptyRowCount = completelyEmptyRowCount,
            overallMissingRate = overallMissingRate,
            columns = columnProfiles,
            correlatedPairs = correlatedPairs,
            qualityIssues = qualityIssues,
            healthScore = healthScore,
            maskedSampleRows = maskingOutcome.maskedRows,
            maskedFieldsCount = maskingOutcome.maskedFieldsCount
        )
    }

    private fun isMissing(value: String): Boolean {
        return value.trim().lowercase(Locale.ROOT) in MISSING_TOKENS
    }

    private fun parseCleanNumber(raw: String): Double? {
        val cleaned = raw.trim()
            .replace(",", "")
            .removePrefix("$")
            .removePrefix("€")
            .removePrefix("£")
            .removeSuffix("%")
            .trim()
        return cleaned.toDoubleOrNull()?.takeIf { it.isFinite() }
    }

    private fun inferColumnType(nonMissing: List<String>): ColumnDataType {
        if (nonMissing.isEmpty()) return ColumnDataType.EMPTY
        val sample = nonMissing.take(500)
        val total = sample.size.toDouble()

        val boolMatches = sample.count { it.lowercase(Locale.ROOT) in BOOLEAN_TRUE || it.lowercase(Locale.ROOT) in BOOLEAN_FALSE }
        val pureBoolWords = sample.count {
            val l = it.lowercase(Locale.ROOT)
            l in setOf("true", "false", "yes", "no", "y", "n", "t", "f")
        }
        if (pureBoolWords / total >= 0.90) return ColumnDataType.BOOLEAN

        val numericVals = sample.mapNotNull { parseCleanNumber(it) }
        if (numericVals.size / total >= 0.85) {
            val allInts = numericVals.all { it % 1.0 == 0.0 }
            // Check if 0/1 strictly binary
            val distinctNums = numericVals.toSet()
            if (boolMatches == sample.size && distinctNums.all { it == 0.0 || it == 1.0 } && distinctNums.size <= 2) {
                return ColumnDataType.NUMERIC_INT
            }
            return if (allInts) ColumnDataType.NUMERIC_INT else ColumnDataType.NUMERIC_DECIMAL
        }

        val dateMatches = sample.count { v -> DATE_REGEXES.any { it.matches(v.trim()) } }
        if (dateMatches / total >= 0.80) return ColumnDataType.DATE_TIME

        return ColumnDataType.CATEGORICAL
    }

    private fun detectIdCandidate(
        colName: String,
        dataType: ColumnDataType,
        nonMissingCount: Int,
        uniqueRate: Double
    ): Boolean {
        if (nonMissingCount == 0) return ID_NAME_HINT_REGEX.containsMatchIn(colName.trim())
        val nameHintsId = ID_NAME_HINT_REGEX.containsMatchIn(colName.trim())
        if (nameHintsId && uniqueRate >= 0.90 && dataType != ColumnDataType.NUMERIC_DECIMAL) {
            return true
        }
        if (dataType == ColumnDataType.CATEGORICAL && nonMissingCount >= 15 && uniqueRate >= 0.98) {
            return true
        }
        if (dataType == ColumnDataType.NUMERIC_INT && nonMissingCount >= 50 && uniqueRate >= 1.0) {
            return true
        }
        return false
    }

    private fun computeNumericStats(values: List<Double>): NumericStats? {
        if (values.isEmpty()) return null
        val sorted = values.sorted()
        val n = sorted.size
        val min = sorted.first()
        val max = sorted.last()
        val mean = sorted.sum() / n
        val median = percentile(sorted, 50.0)
        val q1 = percentile(sorted, 25.0)
        val q3 = percentile(sorted, 75.0)
        val iqr = (q3 - q1).coerceAtLeast(0.0)
        val lowerBound = q1 - 1.5 * iqr
        val upperBound = q3 + 1.5 * iqr
        val outlierCount = if (iqr > 0.0) {
            sorted.count { it < lowerBound || it > upperBound }
        } else 0

        val variance = if (n > 1) {
            sorted.sumOf { (it - mean) * (it - mean) } / (n - 1)
        } else 0.0
        val stdDev = sqrt(variance)

        val bins = buildHistogram(sorted, min, max, 6)

        return NumericStats(
            min = min,
            max = max,
            mean = mean,
            median = median,
            stdDev = stdDev,
            q1 = q1,
            q3 = q3,
            iqr = iqr,
            outlierCount = outlierCount,
            lowerBound = lowerBound,
            upperBound = upperBound,
            histogramBins = bins
        )
    }

    private fun percentile(sorted: List<Double>, p: Double): Double {
        if (sorted.size == 1) return sorted[0]
        val rank = (p / 100.0) * (sorted.size - 1)
        val lo = floor(rank).toInt()
        val hi = ceil(rank).toInt()
        val frac = rank - lo
        return sorted[lo] + frac * (sorted[hi] - sorted[lo])
    }

    private fun buildHistogram(sorted: List<Double>, min: Double, max: Double, binCount: Int): List<HistogramBin> {
        if (sorted.isEmpty()) return emptyList()
        if (min == max) {
            return listOf(HistogramBin(formatCompact(min), min, max, sorted.size))
        }
        val width = (max - min) / binCount
        val counts = IntArray(binCount)
        for (v in sorted) {
            val idx = ((v - min) / width).toInt().coerceIn(0, binCount - 1)
            counts[idx]++
        }
        return (0 until binCount).map { i ->
            val s = min + i * width
            val e = min + (i + 1) * width
            HistogramBin(
                label = formatCompact(s),
                start = s,
                end = e,
                count = counts[i]
            )
        }
    }

    private fun pearsonCorrelation(a: List<Double?>, b: List<Double?>): Double? {
        var n = 0
        var sumA = 0.0
        var sumB = 0.0
        for (i in a.indices) {
            val va = a[i]
            val vb = b[i]
            if (va != null && vb != null) {
                sumA += va
                sumB += vb
                n++
            }
        }
        if (n < 5) return null
        val meanA = sumA / n
        val meanB = sumB / n
        var num = 0.0
        var denA = 0.0
        var denB = 0.0
        for (i in a.indices) {
            val va = a[i]
            val vb = b[i]
            if (va != null && vb != null) {
                val da = va - meanA
                val db = vb - meanB
                num += da * db
                denA += da * da
                denB += db * db
            }
        }
        val denom = sqrt(denA * denB)
        if (denom <= 1e-12) return null
        return (num / denom).coerceIn(-1.0, 1.0)
    }

    private fun buildQualityIssues(
        rowCount: Int,
        nonEmptyRowCount: Int,
        completelyEmptyRowCount: Int,
        duplicateRowCount: Int,
        duplicateRowRate: Double,
        columnProfiles: List<ColumnProfile>,
        correlatedPairs: List<CorrelatedPair>
    ): List<QualityIssue> {
        val issues = mutableListOf<QualityIssue>()

        if (rowCount == 0 || nonEmptyRowCount == 0) {
            issues.add(
                QualityIssue(
                    id = "no_data_rows",
                    title = "No populated data rows",
                    description = if (rowCount == 0) {
                        "This file contains column headers only and zero data rows."
                    } else {
                        "All $rowCount rows in this sheet are completely blank."
                    },
                    severity = QualitySeverity.CRITICAL,
                    category = QualityCategory.EMPTY_ROWS,
                    affectedColumns = columnProfiles.map { it.name },
                    metricValue = "$nonEmptyRowCount / $rowCount populated"
                )
            )
        } else if (completelyEmptyRowCount > 0) {
            issues.add(
                QualityIssue(
                    id = "empty_rows",
                    title = "$completelyEmptyRowCount completely blank rows",
                    description = "Empty rows inflate row counts and should be dropped prior to analysis.",
                    severity = if (completelyEmptyRowCount > rowCount * 0.2) QualitySeverity.CRITICAL else QualitySeverity.WARNING,
                    category = QualityCategory.EMPTY_ROWS,
                    affectedColumns = emptyList(),
                    metricValue = "$completelyEmptyRowCount rows"
                )
            )
        }

        if (duplicateRowCount > 0) {
            val pct = String.format(Locale.US, "%.1f%%", duplicateRowRate * 100)
            issues.add(
                QualityIssue(
                    id = "duplicate_rows",
                    title = "$duplicateRowCount duplicate rows detected",
                    description = "Exact duplicate records ($pct of populated rows) can bias model weights and leak between train/test splits.",
                    severity = if (duplicateRowRate >= 0.05) QualitySeverity.WARNING else QualitySeverity.INFO,
                    category = QualityCategory.DUPLICATES,
                    affectedColumns = emptyList(),
                    metricValue = "$duplicateRowCount ($pct)"
                )
            )
        }

        val emptyCols = columnProfiles.filter { it.dataType == ColumnDataType.EMPTY }
        if (emptyCols.isNotEmpty() && nonEmptyRowCount > 0) {
            issues.add(
                QualityIssue(
                    id = "empty_cols",
                    title = "${emptyCols.size} completely empty column(s)",
                    description = "Columns with 100% missing values carry zero signal and should be dropped.",
                    severity = QualitySeverity.CRITICAL,
                    category = QualityCategory.MISSING_DATA,
                    affectedColumns = emptyCols.map { it.name },
                    metricValue = "100% missing"
                )
            )
        }

        val highMissingCols = columnProfiles.filter { it.dataType != ColumnDataType.EMPTY && it.missingRate >= 0.25 }
        for (col in highMissingCols) {
            val pct = String.format(Locale.US, "%.1f%%", col.missingRate * 100)
            issues.add(
                QualityIssue(
                    id = "missing_${col.index}",
                    title = "High missingness in \"${col.name}\"",
                    description = "${col.missingCount} of ${col.totalCount} values ($pct) are missing. Consider model-based imputation or dropping.",
                    severity = if (col.missingRate >= 0.5) QualitySeverity.CRITICAL else QualitySeverity.WARNING,
                    category = QualityCategory.MISSING_DATA,
                    affectedColumns = listOf(col.name),
                    metricValue = "$pct missing"
                )
            )
        }

        val mildMissingCols = columnProfiles.filter {
            it.dataType != ColumnDataType.EMPTY && it.missingCount > 0 && it.missingRate < 0.25
        }
        if (mildMissingCols.isNotEmpty()) {
            val totalMildMissing = mildMissingCols.sumOf { it.missingCount }
            val breakdown = mildMissingCols.joinToString(", ") { col ->
                "${col.name} (${col.missingCount}, ${String.format(Locale.US, "%.1f%%", col.missingRate * 100)})"
            }
            val maxRate = mildMissingCols.maxOf { it.missingRate }
            issues.add(
                QualityIssue(
                    id = "missing_moderate",
                    title = "Missing values in ${mildMissingCols.size} column(s)",
                    description = "Detected $totalMildMissing missing cell(s): $breakdown. Impute numeric gaps (median/KNN) and categorical gaps (mode/\"Unknown\") plus missingness indicator flags.",
                    severity = if (maxRate >= 0.10) QualitySeverity.WARNING else QualitySeverity.INFO,
                    category = QualityCategory.MISSING_DATA,
                    affectedColumns = mildMissingCols.map { it.name },
                    metricValue = "$totalMildMissing cells"
                )
            )
        }

        val idCols = columnProfiles.filter { it.isIdCandidate }
        if (idCols.isNotEmpty()) {
            issues.add(
                QualityIssue(
                    id = "id_columns",
                    title = "${idCols.size} identifier column(s) flagged",
                    description = "High-uniqueness ID columns cause memorization/overfitting if passed directly into ML models; exclude from features.",
                    severity = QualitySeverity.INFO,
                    category = QualityCategory.ID_COLUMN,
                    affectedColumns = idCols.map { it.name },
                    metricValue = "${idCols.size} col(s)"
                )
            )
        }

        val constantCols = columnProfiles.filter { it.isConstant }
        if (constantCols.isNotEmpty()) {
            issues.add(
                QualityIssue(
                    id = "constant_columns",
                    title = "${constantCols.size} constant (zero-variance) column(s)",
                    description = "Columns holding a single unique value provide zero predictive or clustering power.",
                    severity = QualitySeverity.WARNING,
                    category = QualityCategory.CONSTANT_COLUMN,
                    affectedColumns = constantCols.map { it.name },
                    metricValue = "1 unique value"
                )
            )
        }

        for (col in columnProfiles.filter { it.isImbalanced }) {
            val minPct = String.format(Locale.US, "%.1f%%", (col.minorityClassRate ?: 0.0) * 100)
            issues.add(
                QualityIssue(
                    id = "imbalance_${col.index}",
                    title = "Class imbalance in \"${col.name}\"",
                    description = "Minority class \"${col.minorityClassLabel}\" represents only $minPct of non-missing rows. Use stratified splits & PR-AUC/F1.",
                    severity = if ((col.minorityClassRate ?: 1.0) < 0.10) QualitySeverity.CRITICAL else QualitySeverity.WARNING,
                    category = QualityCategory.CLASS_IMBALANCE,
                    affectedColumns = listOf(col.name),
                    metricValue = "$minPct minority"
                )
            )
        }

        for (pair in correlatedPairs) {
            val rFmt = String.format(Locale.US, "%.2f", pair.pearsonR)
            issues.add(
                QualityIssue(
                    id = "corr_${pair.columnA}_${pair.columnB}",
                    title = "High correlation: \"${pair.columnA}\" & \"${pair.columnB}\"",
                    description = "Strong linear correlation (r = $rFmt) introduces multicollinearity in linear/logistic models.",
                    severity = if (abs(pair.pearsonR) >= 0.92) QualitySeverity.WARNING else QualitySeverity.INFO,
                    category = QualityCategory.HIGH_CORRELATION,
                    affectedColumns = listOf(pair.columnA, pair.columnB),
                    metricValue = "r = $rFmt"
                )
            )
        }

        for (col in columnProfiles) {
            val stats = col.numericStats ?: continue
            val nonMissing = col.totalCount - col.missingCount
            if (nonMissing >= 10 && stats.outlierCount > 0) {
                val outRate = stats.outlierCount.toDouble() / nonMissing
                if (outRate >= 0.03 || stats.outlierCount >= 5) {
                    val pct = String.format(Locale.US, "%.1f%%", outRate * 100)
                    issues.add(
                        QualityIssue(
                            id = "outliers_${col.index}",
                            title = "Outliers in \"${col.name}\"",
                            description = "${stats.outlierCount} values ($pct) fall outside 1.5×IQR bounds [${formatCompact(stats.lowerBound)}, ${formatCompact(stats.upperBound)}].",
                            severity = if (outRate >= 0.10) QualitySeverity.WARNING else QualitySeverity.INFO,
                            category = QualityCategory.OUTLIERS,
                            affectedColumns = listOf(col.name),
                            metricValue = "${stats.outlierCount} ($pct)"
                        )
                    )
                }
            }
        }

        return issues.sortedBy {
            when (it.severity) {
                QualitySeverity.CRITICAL -> 0
                QualitySeverity.WARNING -> 1
                QualitySeverity.INFO -> 2
            }
        }
    }

    private fun computeHealthScore(
        rowCount: Int,
        nonEmptyRowCount: Int,
        overallMissingRate: Double,
        duplicateRowRate: Double,
        columnProfiles: List<ColumnProfile>,
        correlatedPairs: List<CorrelatedPair>
    ): HealthScoreBreakdown {
        if (rowCount == 0 || nonEmptyRowCount == 0) {
            return HealthScoreBreakdown(
                score = 0,
                completenessPenalty = 100,
                duplicatePenalty = 0,
                structuralPenalty = 0,
                redundancyPenalty = 0,
                formulaText = "100 - 100 (No populated data rows) = 0 / 100",
                gradeLabel = "Unusable (No Data)"
            )
        }

        val completenessPenalty = (overallMissingRate * 35.0).roundToInt().coerceIn(0, 35)
        val duplicatePenalty = (duplicateRowRate * 30.0).roundToInt().coerceIn(0, 15)

        val emptyOrConstantCount = columnProfiles.count { it.dataType == ColumnDataType.EMPTY || it.isConstant }
        val outlierHeavyCount = columnProfiles.count { col ->
            val stats = col.numericStats ?: return@count false
            val nonMissing = (col.totalCount - col.missingCount).coerceAtLeast(1)
            stats.outlierCount.toDouble() / nonMissing >= 0.08
        }
        val structuralPenalty = (emptyOrConstantCount * 5 + outlierHeavyCount * 4).coerceIn(0, 25)

        val severeCorrCount = correlatedPairs.count { abs(it.pearsonR) >= 0.85 }
        val imbalancedCount = columnProfiles.count { it.isImbalanced }
        val redundancyPenalty = (severeCorrCount * 5 + imbalancedCount * 4).coerceIn(0, 25)

        val score = (100 - completenessPenalty - duplicatePenalty - structuralPenalty - redundancyPenalty)
            .coerceIn(0, 100)

        val gradeLabel = when {
            score >= 85 -> "Excellent"
            score >= 70 -> "Good"
            score >= 50 -> "Fair"
            else -> "Needs Cleaning"
        }

        val formula = "100 - $completenessPenalty (Missing) - $duplicatePenalty (Duplicates) - $structuralPenalty (Constant/Outliers) - $redundancyPenalty (Corr/Imbalance) = $score / 100"

        return HealthScoreBreakdown(
            score = score,
            completenessPenalty = completenessPenalty,
            duplicatePenalty = duplicatePenalty,
            structuralPenalty = structuralPenalty,
            redundancyPenalty = redundancyPenalty,
            formulaText = formula,
            gradeLabel = gradeLabel
        )
    }

    fun formatCompact(value: Double): String {
        return when {
            abs(value) >= 1_000_000 -> String.format(Locale.US, "%.1fM", value / 1_000_000)
            abs(value) >= 1_000 -> String.format(Locale.US, "%.1fK", value / 1_000)
            value % 1.0 == 0.0 -> String.format(Locale.US, "%.0f", value)
            else -> String.format(Locale.US, "%.2f", value)
        }
    }
}
