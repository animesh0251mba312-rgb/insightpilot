package com.example.data

import com.example.domain.AiAdvisorResult
import com.example.domain.DatasetProfile
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object ReportExporter {

    fun buildMarkdownReport(
        profile: DatasetProfile,
        aiResult: AiAdvisorResult?
    ): String {
        val sb = StringBuilder()
        val timestamp = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date())

        sb.appendLine("# InsightPilot Analytics Advisory Report")
        sb.appendLine()
        sb.appendLine("- **File:** `${profile.fileName}` (${profile.format.label})")
        sb.appendLine("- **Sheet:** `${profile.sheetName}`")
        sb.appendLine("- **Generated:** $timestamp")
        if (aiResult != null && aiResult.generatedWithGoal?.isNotBlank() == true) {
            sb.appendLine("- **Business Goal:** ${aiResult.generatedWithGoal}")
        }
        sb.appendLine("- **Privacy Protection:** ${profile.maskedFieldsCount} PII field(s) masked before AI analysis")
        sb.appendLine()

        sb.appendLine("## 1. Executive Data Health Score")
        sb.appendLine()
        sb.appendLine("- **Score:** **${profile.healthScore.score} / 100** (${profile.healthScore.gradeLabel})")
        sb.appendLine("- **Formula:** `${profile.healthScore.formulaText}`")
        sb.appendLine("- **Rows:** ${profile.rowCount} total (${profile.nonEmptyRowCount} populated, ${profile.completelyEmptyRowCount} blank)")
        sb.appendLine("- **Columns:** ${profile.columnCount}")
        sb.appendLine("- **Duplicate Rows:** ${profile.duplicateRowCount} (${pct(profile.duplicateRowRate)})")
        sb.appendLine("- **Overall Missingness:** ${pct(profile.overallMissingRate)}")
        sb.appendLine()

        sb.appendLine("## 2. Column Profile Summary")
        sb.appendLine()
        sb.appendLine("| Column | Type | Missing | Unique | Flags / Key Stats |")
        sb.appendLine("| :--- | :--- | :--- | :--- | :--- |")
        for (col in profile.columns) {
            val flags = buildList {
                if (col.isIdCandidate) add("ID")
                if (col.isConstant) add("Constant")
                if (col.isImbalanced) add("Imbalanced")
                col.numericStats?.let { s ->
                    add("mean=${fmt(s.mean)}, med=${fmt(s.median)}, outliers=${s.outlierCount}")
                }
            }.joinToString("; ").ifBlank {
                col.topValues.take(2).joinToString(", ") { "${it.value} (${it.count})" }.ifBlank { "—" }
            }
            sb.appendLine(
                "| `${col.name}` | ${col.dataType.label} | ${col.missingCount} (${pct(col.missingRate)}) | ${col.uniqueCount} | $flags |"
            )
        }
        sb.appendLine()

        if (profile.correlatedPairs.isNotEmpty()) {
            sb.appendLine("### Highly Correlated Numeric Features (|r| >= 0.75)")
            sb.appendLine()
            for (pair in profile.correlatedPairs) {
                sb.appendLine("- `${pair.columnA}` ↔ `${pair.columnB}`: **r = ${String.format(Locale.US, "%.3f", pair.pearsonR)}**")
            }
            sb.appendLine()
        }

        sb.appendLine("## 3. Data Quality Issues")
        sb.appendLine()
        if (profile.qualityIssues.isEmpty()) {
            sb.appendLine("No material data quality issues were detected.")
        } else {
            for (issue in profile.qualityIssues) {
                sb.appendLine("- **[${issue.severity.label}] ${issue.title}** (${issue.metricValue}) — ${issue.description}")
            }
        }
        sb.appendLine()

        sb.appendLine("## 4. AI Analytics Recommendations")
        sb.appendLine()
        if (aiResult == null) {
            sb.appendLine("_AI recommendations have not been generated yet for this dataset._")
        } else {
            sb.appendLine("### Dataset Summary")
            sb.appendLine(aiResult.datasetSummary)
            sb.appendLine()
            sb.appendLine("**Target Detection:** ${aiResult.targetDetectionNote}")
            sb.appendLine()

            for ((idx, obj) in aiResult.objectives.withIndex()) {
                sb.appendLine("### Objective ${idx + 1}: ${obj.objectiveName} (${obj.problemType})")
                sb.appendLine("- **Target Variable:** `${obj.targetColumn}`")
                sb.appendLine("- **Input Variables:** ${obj.inputColumns.joinToString(", ") { "`$it`" }.ifBlank { "All relevant non-ID features" }}")
                sb.appendLine("- **Rationale:** ${obj.rationale}")
                sb.appendLine("- **Best Recommended Algorithm:** **${obj.bestAlgorithm}** — ${obj.bestAlgorithmJustification}")
                sb.appendLine()
                sb.appendLine("**Preprocessing Steps:**")
                obj.preprocessingSteps.forEachIndexed { sIdx, step ->
                    sb.appendLine("${sIdx + 1}. $step")
                }
                sb.appendLine()
                sb.appendLine("**Ranked Algorithms:**")
                for (alg in obj.rankedAlgorithms) {
                    sb.appendLine("- **${alg.algorithmName}** (Suitability: ${alg.suitabilityScore}/100 | Metric: `${alg.evaluationMetric}`): ${alg.reason}")
                }
                sb.appendLine()
                if (obj.statisticalTechniques.isNotEmpty()) {
                    sb.appendLine("**Complementary Statistical Techniques:**")
                    for (tech in obj.statisticalTechniques) {
                        sb.appendLine("- $tech")
                    }
                    sb.appendLine()
                }
            }

            sb.appendLine("## 5. Business Insights & Limitations")
            sb.appendLine()
            sb.appendLine("### Business Applications")
            for (app in aiResult.businessApplications) sb.appendLine("- $app")
            sb.appendLine()
            sb.appendLine("### Expected Outcomes")
            for (out in aiResult.expectedOutcomes) sb.appendLine("- $out")
            sb.appendLine()
            sb.appendLine("### Limitations & Caveats")
            for (lim in aiResult.limitations) sb.appendLine("- $lim")
        }

        return sb.toString()
    }

    private fun pct(rate: Double): String = String.format(Locale.US, "%.1f%%", rate * 100.0)
    private fun fmt(v: Double): String = String.format(Locale.US, "%.2f", v)
}
