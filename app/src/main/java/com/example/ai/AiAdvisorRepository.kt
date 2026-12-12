package com.example.ai

import android.util.Log
import com.example.domain.AiAdvisorResult
import com.example.domain.AnalyticsObjective
import com.example.domain.ColumnDataType
import com.example.domain.DatasetProfile
import com.example.domain.RankedAlgorithm
import com.google.firebase.Firebase
import com.google.firebase.ai.GenerativeModel
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.QuotaExceededException
import com.google.firebase.ai.type.RequestTimeoutException
import com.google.firebase.ai.type.Schema
import com.google.firebase.ai.type.ServerException
import com.google.firebase.ai.type.ThinkingLevel
import com.google.firebase.ai.type.content
import com.google.firebase.ai.type.generationConfig
import com.google.firebase.ai.type.thinkingConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

private const val TAG = "AiAdvisorRepository"
private const val PRIMARY_TIMEOUT_MS = 25_000L
private const val FALLBACK_TIMEOUT_MS = 35_000L

private val TRANSIENT_HTTP_STATUS_REGEX = Regex("\\b(?:429|503|504)\\b")
private val NON_TRANSIENT_HTTP_STATUS_REGEX = Regex("\\b(?:400|401|403)\\b")
private val TRANSIENT_SERVER_ERROR_PHRASES = listOf(
    "unavailable",
    "overloaded",
    "high demand",
    "resource exhausted",
    "resource_exhausted",
    "quota",
    "rate limit",
    "too many requests",
    "deadline exceeded",
)

class AiAdvisorRepository {

    private val advisorSchema: Schema by lazy {
        Schema.obj(
            properties = mapOf(
                "datasetSummary" to Schema.string(
                    description = "Concise 2-3 sentence summary of what the dataset represents and its analytical readiness."
                ),
                "targetDetectionNote" to Schema.string(
                    description = "Explanation of whether natural target variable(s) exist or why unsupervised / no-target approaches apply."
                ),
                "objectives" to Schema.array(
                    description = "2 to 4 possible analytics/ML objectives (include unsupervised objectives if no target column exists or if clustering/association adds value).",
                    items = Schema.obj(
                        properties = mapOf(
                            "objectiveName" to Schema.string(description = "Clear objective title"),
                            "problemType" to Schema.string(description = "e.g. Binary Classification, Regression, Clustering (No Target), Association Rules (No Target), Anomaly Detection"),
                            "targetColumn" to Schema.string(description = "Exact column name from AVAILABLE_COLUMNS, or 'None (Unsupervised)' for no-target tasks"),
                            "inputColumns" to Schema.array(
                                items = Schema.string(),
                                description = "List of exact input feature column names from AVAILABLE_COLUMNS (exclude ID and constant columns unless justified)"
                            ),
                            "rationale" to Schema.string(description = "Why this objective fits the dataset and business goal"),
                            "preprocessingSteps" to Schema.array(
                                items = Schema.string(),
                                description = "Ordered preprocessing steps citing exact column names"
                            ),
                            "rankedAlgorithms" to Schema.array(
                                description = "3 to 4 ranked algorithms suited to this objective (not limited to a fixed list), sorted descending by suitabilityScore",
                                items = Schema.obj(
                                    properties = mapOf(
                                        "algorithmName" to Schema.string(description = "Specific algorithm name"),
                                        "suitabilityScore" to Schema.integer(description = "Suitability score from 0 to 100"),
                                        "reason" to Schema.string(description = "Why it fits, explicitly citing actual column names and data characteristics"),
                                        "evaluationMetric" to Schema.string(description = "Recommended primary evaluation metric")
                                    )
                                )
                            ),
                            "bestAlgorithm" to Schema.string(description = "Name of the single best algorithm for this objective"),
                            "bestAlgorithmJustification" to Schema.string(description = "Why this algorithm wins for this objective"),
                            "statisticalTechniques" to Schema.array(
                                items = Schema.string(),
                                description = "Complementary statistical tests/techniques citing actual columns"
                            )
                        )
                    )
                ),
                "businessApplications" to Schema.array(
                    items = Schema.string(),
                    description = "Concrete business applications and decisions enabled by these analyses"
                ),
                "expectedOutcomes" to Schema.array(
                    items = Schema.string(),
                    description = "Measurable expected outcomes and operational improvements"
                ),
                "limitations" to Schema.array(
                    items = Schema.string(),
                    description = "Honest limitations, data quality caveats, bias risks, or missing context"
                )
            )
        )
    }

    private val systemPrompt = content {
        text(
            """
            You are InsightPilot, a principal data scientist and analytics strategist.
            Given a deterministic statistical profile of a dataset (with PII already masked) and an optional business goal, produce structured analytical recommendations in JSON.

            CRITICAL GROUNDING RULES:
            1. NEVER invent, guess, or rename column names. Every column referenced in targetColumn, inputColumns, preprocessingSteps, rankedAlgorithms.reason, and statisticalTechniques MUST be an EXACT match from AVAILABLE_COLUMNS (or "None (Unsupervised)" for targetColumn on unsupervised tasks).
            2. Support datasets with NO target column cleanly: recommend unsupervised objectives such as Clustering (e.g. K-Prototypes, HDBSCAN, GMM), Association Rule Mining (FP-Growth, Apriori), Anomaly Detection (Isolation Forest), or Dimensionality Reduction (UMAP/FAMD/PCA).
            3. Do NOT limit algorithms to a fixed generic list; choose the strongest specialized algorithms for the exact data types, sample size, missingness, imbalance, and multicollinearity present.
            4. Explicitly factor in flagged quality issues (ID columns to drop, constant columns to drop, class imbalance metrics like PR-AUC/F1, correlated pairs for regularization/VIF, outliers, or empty rows).
            5. Keep text crisp, specific, and executive-ready.
            """.trimIndent()
        )
    }

    private fun buildGenerationConfig(level: ThinkingLevel) = generationConfig {
        responseMimeType = "application/json"
        responseSchema = advisorSchema
        maxOutputTokens = 8192
        thinkingConfig = thinkingConfig {
            thinkingLevel = level
        }
    }

    private val primaryModel: GenerativeModel by lazy {
        Firebase.ai.generativeModel(
            modelName = "gemini-4-hydrogen",
            generationConfig = buildGenerationConfig(ThinkingLevel.LOW),
            systemInstruction = systemPrompt
        )
    }

    private val fallbackModel: GenerativeModel by lazy {
        Firebase.ai.generativeModel(
            modelName = "gemini-3.5-flash-lite",
            generationConfig = buildGenerationConfig(ThinkingLevel.MINIMAL),
            systemInstruction = systemPrompt
        )
    }

    private fun isTransientAiFailure(e: Exception): Boolean {
        if (e is RequestTimeoutException || e is QuotaExceededException) {
            return true
        }
        if (e is ServerException) {
            val message = e.message.orEmpty().lowercase(Locale.ROOT)
            if ("app check" in message || NON_TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(message)) {
                return false
            }
            return TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(message) ||
                TRANSIENT_SERVER_ERROR_PHRASES.any { phrase -> phrase in message }
        }
        return false
    }

    private suspend fun <T> runWithFallback(
        block: suspend (GenerativeModel) -> T
    ): T {
        try {
            return withTimeout(PRIMARY_TIMEOUT_MS) { block(primaryModel) }
        } catch (e: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            Log.w(TAG, "Primary model timed out after ${PRIMARY_TIMEOUT_MS}ms; falling back", e)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!isTransientAiFailure(e)) {
                throw e
            }
            Log.w(TAG, "Primary model hit transient error; falling back", e)
        }
        return withTimeout(FALLBACK_TIMEOUT_MS) { block(fallbackModel) }
    }

    suspend fun generateRecommendations(
        profile: DatasetProfile,
        businessGoal: String?
    ): AiAdvisorResult {
        val prompt = buildProfilePrompt(profile, businessGoal)
        val jsonText = runWithFallback { model ->
            val buffer = StringBuilder()
            model.generateContentStream(prompt).collect { chunk ->
                val delta = chunk.text
                if (!delta.isNullOrEmpty()) {
                    buffer.append(delta)
                }
            }
            buffer.toString()
        }

        if (jsonText.isBlank()) {
            throw IllegalStateException("Gemini returned an empty response.")
        }

        return parseAdvisorJson(
            jsonText = jsonText,
            validColumns = profile.columns.map { it.name }.toSet(),
            goal = businessGoal?.takeIf { it.isNotBlank() }
        )
    }

    private fun buildProfilePrompt(profile: DatasetProfile, businessGoal: String?): String {
        val sb = StringBuilder()
        sb.appendLine("FILE: ${profile.fileName} (Sheet: ${profile.sheetName}, Format: ${profile.format.label})")
        if (!businessGoal.isNullOrBlank()) {
            sb.appendLine("USER BUSINESS GOAL: $businessGoal")
        } else {
            sb.appendLine("USER BUSINESS GOAL: None specified — infer the highest-impact analytical & ML objectives from the schema and data.")
        }
        sb.appendLine()
        sb.appendLine("DATASET OVERVIEW:")
        sb.appendLine("- Total Rows: ${profile.rowCount} (Populated: ${profile.nonEmptyRowCount}, Empty Rows: ${profile.completelyEmptyRowCount})")
        sb.appendLine("- Total Columns: ${profile.columnCount}")
        sb.appendLine("- Duplicate Rows: ${profile.duplicateRowCount} (${String.format(Locale.US, "%.1f%%", profile.duplicateRowRate * 100)})")
        sb.appendLine("- Overall Missing Rate: ${String.format(Locale.US, "%.1f%%", profile.overallMissingRate * 100)}")
        sb.appendLine("- Data Health Score: ${profile.healthScore.score}/100 (${profile.healthScore.gradeLabel})")
        sb.appendLine()
        sb.appendLine("AVAILABLE_COLUMNS (use ONLY these exact names):")
        sb.appendLine(profile.columns.joinToString(", ") { "\"${it.name}\"" })
        sb.appendLine()
        sb.appendLine("COLUMN PROFILES:")
        for (col in profile.columns) {
            val flags = buildList {
                if (col.isIdCandidate) add("ID_CANDIDATE")
                if (col.isConstant) add("CONSTANT")
                if (col.isImbalanced) add("IMBALANCED(minority='${col.minorityClassLabel}' ${String.format(Locale.US, "%.1f%%", (col.minorityClassRate ?: 0.0) * 100)})")
            }.joinToString(", ")
            val flagStr = if (flags.isNotEmpty()) " | Flags: [$flags]" else ""
            sb.append(
                "- \"${col.name}\" [${col.dataType.label}]: missing=${col.missingCount} (${String.format(Locale.US, "%.1f%%", col.missingRate * 100)}), unique=${col.uniqueCount}$flagStr"
            )
            if (col.numericStats != null && (col.dataType == ColumnDataType.NUMERIC_INT || col.dataType == ColumnDataType.NUMERIC_DECIMAL)) {
                val s = col.numericStats
                sb.append(
                    " | min=${fmt(s.min)}, max=${fmt(s.max)}, mean=${fmt(s.mean)}, median=${fmt(s.median)}, std=${fmt(s.stdDev)}, outliers=${s.outlierCount}"
                )
            } else if (col.topValues.isNotEmpty()) {
                val top = col.topValues.take(4).joinToString("; ") { "${it.value} (${it.count})" }
                sb.append(" | topValues=[$top]")
            }
            sb.appendLine()
        }

        if (profile.correlatedPairs.isNotEmpty()) {
            sb.appendLine()
            sb.appendLine("HIGHLY CORRELATED PAIRS (|r| >= 0.75):")
            for (pair in profile.correlatedPairs.take(10)) {
                sb.appendLine("- \"${pair.columnA}\" <-> \"${pair.columnB}\": r=${String.format(Locale.US, "%.3f", pair.pearsonR)}")
            }
        }

        if (profile.qualityIssues.isNotEmpty()) {
            sb.appendLine()
            sb.appendLine("QUALITY ISSUES:")
            for (issue in profile.qualityIssues.take(12)) {
                sb.appendLine("- [${issue.severity.label}] ${issue.title}: ${issue.description}")
            }
        }

        sb.appendLine()
        sb.appendLine("MASKED SAMPLE ROWS (${profile.maskedSampleRows.size} rows, PII redacted):")
        if (profile.maskedSampleRows.isEmpty()) {
            sb.appendLine("(No populated sample rows available)")
        } else {
            val arr = JSONArray()
            for (row in profile.maskedSampleRows) {
                val obj = JSONObject()
                for ((k, v) in row) obj.put(k, v)
                arr.put(obj)
            }
            sb.appendLine(arr.toString())
        }

        return sb.toString()
    }

    private fun parseAdvisorJson(
        jsonText: String,
        validColumns: Set<String>,
        goal: String?
    ): AiAdvisorResult {
        val root = JSONObject(jsonText)
        val datasetSummary = root.optString("datasetSummary", "")
        val targetDetectionNote = root.optString("targetDetectionNote", "")

        val objectivesArr = root.optJSONArray("objectives") ?: JSONArray()
        val objectives = (0 until objectivesArr.length()).map { i ->
            val obj = objectivesArr.getJSONObject(i)
            val rawTarget = obj.optString("targetColumn", "None (Unsupervised)").trim()
            val sanitizedTarget = when {
                rawTarget.equals("None (Unsupervised)", ignoreCase = true) ||
                    rawTarget.equals("None", ignoreCase = true) ||
                    rawTarget.isBlank() -> "None (Unsupervised)"
                rawTarget in validColumns -> rawTarget
                else -> validColumns.firstOrNull { it.equals(rawTarget, ignoreCase = true) }
                    ?: "None (Unsupervised)"
            }

            val rawInputs = obj.optJSONArray("inputColumns")?.toStringList().orEmpty()
            val sanitizedInputs = rawInputs.mapNotNull { candidate ->
                validColumns.firstOrNull { it == candidate || it.equals(candidate, ignoreCase = true) }
            }.distinct()

            val rankedArr = obj.optJSONArray("rankedAlgorithms") ?: JSONArray()
            val ranked = (0 until rankedArr.length()).map { j ->
                val a = rankedArr.getJSONObject(j)
                RankedAlgorithm(
                    algorithmName = a.optString("algorithmName", "Algorithm"),
                    suitabilityScore = a.optInt("suitabilityScore", 70).coerceIn(0, 100),
                    reason = a.optString("reason", ""),
                    evaluationMetric = a.optString("evaluationMetric", "")
                )
            }.sortedByDescending { it.suitabilityScore }

            AnalyticsObjective(
                objectiveName = obj.optString("objectiveName", "Analytics Objective ${i + 1}"),
                problemType = obj.optString("problemType", "Exploratory"),
                targetColumn = sanitizedTarget,
                inputColumns = sanitizedInputs,
                rationale = obj.optString("rationale", ""),
                preprocessingSteps = obj.optJSONArray("preprocessingSteps")?.toStringList().orEmpty(),
                rankedAlgorithms = ranked,
                bestAlgorithm = obj.optString(
                    "bestAlgorithm",
                    ranked.firstOrNull()?.algorithmName ?: "N/A"
                ),
                bestAlgorithmJustification = obj.optString("bestAlgorithmJustification", ""),
                statisticalTechniques = obj.optJSONArray("statisticalTechniques")?.toStringList().orEmpty()
            )
        }

        return AiAdvisorResult(
            datasetSummary = datasetSummary,
            targetDetectionNote = targetDetectionNote,
            objectives = objectives,
            businessApplications = root.optJSONArray("businessApplications")?.toStringList().orEmpty(),
            expectedOutcomes = root.optJSONArray("expectedOutcomes")?.toStringList().orEmpty(),
            limitations = root.optJSONArray("limitations")?.toStringList().orEmpty(),
            generatedWithGoal = goal
        )
    }

    private fun JSONArray.toStringList(): List<String> =
        (0 until length()).mapNotNull { idx -> optString(idx).takeIf { it.isNotBlank() } }

    private fun fmt(v: Double): String = String.format(Locale.US, "%.2f", v)
}
