package com.example.domain

enum class FileFormat(val label: String, val extensions: List<String>) {
    CSV("CSV", listOf("csv")),
    XLSX("Excel (.xlsx)", listOf("xlsx")),
    XLS("Excel 97-2003 (.xls)", listOf("xls"))
}

data class ParsedSheet(
    val name: String,
    val headers: List<String>,
    val rows: List<List<String>>
)

data class ParsedWorkbook(
    val fileName: String,
    val format: FileFormat,
    val sheets: List<ParsedSheet>
)

enum class ColumnDataType(val label: String) {
    NUMERIC_INT("Integer"),
    NUMERIC_DECIMAL("Decimal"),
    CATEGORICAL("Categorical"),
    BOOLEAN("Boolean"),
    DATE_TIME("Date / Time"),
    EMPTY("Empty")
}

data class HistogramBin(
    val label: String,
    val start: Double,
    val end: Double,
    val count: Int
)

data class NumericStats(
    val min: Double,
    val max: Double,
    val mean: Double,
    val median: Double,
    val stdDev: Double,
    val q1: Double,
    val q3: Double,
    val iqr: Double,
    val outlierCount: Int,
    val lowerBound: Double,
    val upperBound: Double,
    val histogramBins: List<HistogramBin>
)

data class CategoryFrequency(
    val value: String,
    val count: Int,
    val percentage: Double
)

data class ColumnProfile(
    val name: String,
    val index: Int,
    val dataType: ColumnDataType,
    val totalCount: Int,
    val missingCount: Int,
    val missingRate: Double,
    val uniqueCount: Int,
    val uniqueRate: Double,
    val isIdCandidate: Boolean,
    val isConstant: Boolean,
    val isImbalanced: Boolean,
    val minorityClassLabel: String?,
    val minorityClassRate: Double?,
    val numericStats: NumericStats?,
    val topValues: List<CategoryFrequency>,
    val sampleValues: List<String>
)

enum class QualitySeverity(val label: String) {
    CRITICAL("Critical"),
    WARNING("Warning"),
    INFO("Info")
}

enum class QualityCategory(val label: String) {
    MISSING_DATA("Missing Data"),
    EMPTY_ROWS("Empty Rows"),
    DUPLICATES("Duplicates"),
    ID_COLUMN("ID Column"),
    CONSTANT_COLUMN("Constant Column"),
    CLASS_IMBALANCE("Class Imbalance"),
    HIGH_CORRELATION("High Correlation"),
    OUTLIERS("Outliers")
}

data class QualityIssue(
    val id: String,
    val title: String,
    val description: String,
    val severity: QualitySeverity,
    val category: QualityCategory,
    val affectedColumns: List<String>,
    val metricValue: String
)

data class CorrelatedPair(
    val columnA: String,
    val columnB: String,
    val pearsonR: Double
)

data class HealthScoreBreakdown(
    val score: Int,
    val baseScore: Int = 100,
    val completenessPenalty: Int,
    val duplicatePenalty: Int,
    val structuralPenalty: Int,
    val redundancyPenalty: Int,
    val formulaText: String,
    val gradeLabel: String
)

data class DatasetProfile(
    val fileName: String,
    val sheetName: String,
    val format: FileFormat,
    val rowCount: Int,
    val nonEmptyRowCount: Int,
    val columnCount: Int,
    val duplicateRowCount: Int,
    val duplicateRowRate: Double,
    val completelyEmptyRowCount: Int,
    val overallMissingRate: Double,
    val columns: List<ColumnProfile>,
    val correlatedPairs: List<CorrelatedPair>,
    val qualityIssues: List<QualityIssue>,
    val healthScore: HealthScoreBreakdown,
    val maskedSampleRows: List<Map<String, String>>,
    val maskedFieldsCount: Int
)

// AI Advisor Structured Domain Models (from Gemini)
data class RankedAlgorithm(
    val algorithmName: String,
    val suitabilityScore: Int,
    val reason: String,
    val evaluationMetric: String
)

data class AnalyticsObjective(
    val objectiveName: String,
    val problemType: String,
    val targetColumn: String,
    val inputColumns: List<String>,
    val rationale: String,
    val preprocessingSteps: List<String>,
    val rankedAlgorithms: List<RankedAlgorithm>,
    val bestAlgorithm: String,
    val bestAlgorithmJustification: String,
    val statisticalTechniques: List<String>
)

data class AiAdvisorResult(
    val datasetSummary: String,
    val targetDetectionNote: String,
    val objectives: List<AnalyticsObjective>,
    val businessApplications: List<String>,
    val expectedOutcomes: List<String>,
    val limitations: List<String>,
    val generatedWithGoal: String?
)
