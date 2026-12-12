package com.example.ui

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.ai.AiAdvisorRepository
import com.example.data.DataProfiler
import com.example.data.ReportExporter
import com.example.data.SpreadsheetParseException
import com.example.data.SpreadsheetParser
import com.example.data.UrlDatasetFetcher
import com.example.domain.AiAdvisorResult
import com.example.domain.DatasetProfile
import com.example.domain.ParsedWorkbook
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val TAG = "InsightPilotViewModel"

enum class DashboardTab(val title: String) {
    DATA_PROFILE("Data Profile"),
    QUALITY_ISSUES("Quality Issues"),
    RECOMMENDATIONS("Recommendations"),
    BUSINESS_INSIGHTS("Business Insights")
}

sealed interface DatasetUiState {
    data object Empty : DatasetUiState
    data class Parsing(val fileName: String) : DatasetUiState
    data class SheetPicker(val workbook: ParsedWorkbook) : DatasetUiState
    data class Error(val message: String, val fileName: String? = null) : DatasetUiState
    data class Ready(
        val workbook: ParsedWorkbook,
        val selectedSheetIndex: Int,
        val profile: DatasetProfile
    ) : DatasetUiState
}

sealed interface AiUiState {
    data object Idle : AiUiState
    data object Loading : AiUiState
    data class Success(val result: AiAdvisorResult) : AiUiState
    data class Error(val message: String) : AiUiState
}

class InsightPilotViewModel(
    private val aiRepository: AiAdvisorRepository = AiAdvisorRepository()
) : ViewModel() {

    private val _datasetState = MutableStateFlow<DatasetUiState>(DatasetUiState.Empty)
    val datasetState: StateFlow<DatasetUiState> = _datasetState.asStateFlow()

    private val _aiState = MutableStateFlow<AiUiState>(AiUiState.Idle)
    val aiState: StateFlow<AiUiState> = _aiState.asStateFlow()

    private val _selectedTab = MutableStateFlow(DashboardTab.DATA_PROFILE)
    val selectedTab: StateFlow<DashboardTab> = _selectedTab.asStateFlow()

    private val _businessGoal = MutableStateFlow("")
    val businessGoal: StateFlow<String> = _businessGoal.asStateFlow()

    private val _exportBannerMessage = MutableStateFlow<String?>(null)
    val exportBannerMessage: StateFlow<String?> = _exportBannerMessage.asStateFlow()

    private var aiJob: Job? = null

    fun selectTab(tab: DashboardTab) {
        _selectedTab.value = tab
    }

    fun updateBusinessGoal(goal: String) {
        _businessGoal.value = goal
    }

    fun clearExportBanner() {
        _exportBannerMessage.value = null
    }

    fun onFilePicked(context: Context, uri: Uri) {
        viewModelScope.launch {
            val fileName = resolveFileName(context, uri)
            _datasetState.value = DatasetUiState.Parsing(fileName)
            _aiState.value = AiUiState.Idle
            aiJob?.cancel()

            try {
                val mimeType = context.contentResolver.getType(uri)
                val bytes = withContext(Dispatchers.IO) {
                    context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                        ?: throw SpreadsheetParseException.CorruptFile("Unable to open the selected file stream.")
                }

                val workbook = withContext(Dispatchers.Default) {
                    SpreadsheetParser.parse(fileName, bytes, mimeType)
                }

                if (workbook.sheets.size > 1) {
                    _datasetState.value = DatasetUiState.SheetPicker(workbook)
                } else {
                    profileAndActivateSheet(workbook, 0)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: SpreadsheetParseException) {
                Log.w(TAG, "Spreadsheet parse error for $fileName", e)
                _datasetState.value = DatasetUiState.Error(e.message ?: "Failed to parse file.", fileName)
            } catch (e: Exception) {
                Log.e(TAG, "Unexpected file load error for $fileName", e)
                _datasetState.value = DatasetUiState.Error(
                    e.localizedMessage ?: "An unexpected error occurred while reading the file.",
                    fileName
                )
            }
        }
    }

    fun listAttachedFiles(context: Context): List<String> {
        return try {
            context.assets.list("uploads")
                ?.filter { name ->
                    val ext = name.substringAfterLast('.', "").lowercase()
                    ext in setOf("csv", "tsv", "xlsx", "xlsm", "xls")
                }
                ?.sorted()
                .orEmpty()
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun onAssetFileSelected(context: Context, fileName: String) {
        viewModelScope.launch {
            _datasetState.value = DatasetUiState.Parsing(fileName)
            _aiState.value = AiUiState.Idle
            aiJob?.cancel()

            try {
                val bytes = withContext(Dispatchers.IO) {
                    context.assets.open("uploads/$fileName").use { it.readBytes() }
                }

                val workbook = withContext(Dispatchers.Default) {
                    SpreadsheetParser.parse(fileName, bytes)
                }

                if (workbook.sheets.size > 1) {
                    _datasetState.value = DatasetUiState.SheetPicker(workbook)
                } else {
                    profileAndActivateSheet(workbook, 0)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: SpreadsheetParseException) {
                Log.w(TAG, "Spreadsheet parse error for $fileName", e)
                _datasetState.value = DatasetUiState.Error(e.message ?: "Failed to parse file.", fileName)
            } catch (e: Exception) {
                Log.e(TAG, "Unexpected asset load error for $fileName", e)
                _datasetState.value = DatasetUiState.Error(
                    e.localizedMessage ?: "An unexpected error occurred while reading the file.",
                    fileName
                )
            }
        }
    }

    fun onPastedCsvSubmitted(csvText: String, label: String = "pasted_dataset.csv") {
        viewModelScope.launch {
            _datasetState.value = DatasetUiState.Parsing(label)
            _aiState.value = AiUiState.Idle
            aiJob?.cancel()

            try {
                val bytes = csvText.toByteArray(Charsets.UTF_8)
                val workbook = withContext(Dispatchers.Default) {
                    SpreadsheetParser.parse(label, bytes, "text/csv")
                }
                profileAndActivateSheet(workbook, 0)
            } catch (e: CancellationException) {
                throw e
            } catch (e: SpreadsheetParseException) {
                _datasetState.value = DatasetUiState.Error(e.message ?: "Could not parse pasted CSV.", label)
            } catch (e: Exception) {
                _datasetState.value = DatasetUiState.Error(
                    e.localizedMessage ?: "Failed to parse pasted CSV text.",
                    label
                )
            }
        }
    }

    fun onUrlSubmitted(rawUrl: String) {
        viewModelScope.launch {
            val previewName = rawUrl.trim().ifEmpty { "web_link" }
            _datasetState.value = DatasetUiState.Parsing(previewName)
            _aiState.value = AiUiState.Idle
            aiJob?.cancel()

            try {
                val fetched = withContext(Dispatchers.IO) {
                    UrlDatasetFetcher.fetch(rawUrl)
                }
                val workbook = withContext(Dispatchers.Default) {
                    SpreadsheetParser.parse(fetched.fileName, fetched.bytes, fetched.contentType)
                }
                if (workbook.sheets.size > 1) {
                    _datasetState.value = DatasetUiState.SheetPicker(workbook)
                } else {
                    profileAndActivateSheet(workbook, 0)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: SpreadsheetParseException) {
                Log.w(TAG, "Web link parse error for $previewName", e)
                _datasetState.value = DatasetUiState.Error(e.message ?: "Could not load file from web link.", previewName)
            } catch (e: Exception) {
                Log.e(TAG, "Unexpected web link load error for $previewName", e)
                _datasetState.value = DatasetUiState.Error(
                    e.localizedMessage ?: "Failed to download file from web link. Check your network connection and URL.",
                    previewName
                )
            }
        }
    }

    fun selectSheet(workbook: ParsedWorkbook, sheetIndex: Int) {
        viewModelScope.launch {
            _datasetState.value = DatasetUiState.Parsing("${workbook.fileName} (${workbook.sheets[sheetIndex].name})")
            profileAndActivateSheet(workbook, sheetIndex)
        }
    }

    fun reopenSheetPicker() {
        val ready = _datasetState.value as? DatasetUiState.Ready ?: return
        if (ready.workbook.sheets.size > 1) {
            _datasetState.value = DatasetUiState.SheetPicker(ready.workbook)
        }
    }

    private suspend fun profileAndActivateSheet(workbook: ParsedWorkbook, sheetIndex: Int) {
        val sheet = workbook.sheets[sheetIndex]
        val profile = withContext(Dispatchers.Default) {
            DataProfiler.profile(
                fileName = workbook.fileName,
                format = workbook.format,
                sheet = sheet
            )
        }
        _datasetState.value = DatasetUiState.Ready(
            workbook = workbook,
            selectedSheetIndex = sheetIndex,
            profile = profile
        )
        _selectedTab.value = DashboardTab.DATA_PROFILE
        runAiAdvisor()
    }

    fun runAiAdvisor() {
        val ready = _datasetState.value as? DatasetUiState.Ready ?: return
        aiJob?.cancel()
        aiJob = viewModelScope.launch {
            _aiState.value = AiUiState.Loading
            val goal = _businessGoal.value.trim().takeIf { it.isNotEmpty() }
            try {
                val result = aiRepository.generateRecommendations(ready.profile, goal)
                _aiState.value = AiUiState.Success(result)
            } catch (e: TimeoutCancellationException) {
                Log.e(TAG, "AI recommendation request timed out", e)
                _aiState.value = AiUiState.Error(
                    "AI analysis timed out. Please check your connection and tap Retry Analysis."
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "AI recommendation generation failed", e)
                _aiState.value = AiUiState.Error(
                    e.localizedMessage ?: "Failed to generate AI recommendations."
                )
            }
        }
    }

    fun exportReportToUri(context: Context, uri: Uri) {
        val ready = _datasetState.value as? DatasetUiState.Ready ?: return
        val aiResult = (_aiState.value as? AiUiState.Success)?.result
        viewModelScope.launch {
            try {
                val markdown = withContext(Dispatchers.Default) {
                    ReportExporter.buildMarkdownReport(ready.profile, aiResult)
                }
                withContext(Dispatchers.IO) {
                    context.contentResolver.openOutputStream(uri)?.use { out ->
                        out.write(markdown.toByteArray(Charsets.UTF_8))
                        out.flush()
                    } ?: error("Unable to open output stream for report.")
                }
                _exportBannerMessage.value = "Analytics report saved successfully."
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Failed to export report", e)
                _exportBannerMessage.value = "Export failed: ${e.localizedMessage ?: "Could not write file."}"
            }
        }
    }

    fun suggestedReportFileName(): String {
        val ready = _datasetState.value as? DatasetUiState.Ready
        val base = ready?.profile?.fileName?.substringBeforeLast('.')?.replace(Regex("[^A-Za-z0-9_-]"), "_")
            ?: "insightpilot"
        return "${base}_analytics_report.md"
    }

    fun resetToUpload() {
        aiJob?.cancel()
        _aiState.value = AiUiState.Idle
        _datasetState.value = DatasetUiState.Empty
        _businessGoal.value = ""
    }

    private fun resolveFileName(context: Context, uri: Uri): String {
        var name: String? = null
        if (uri.scheme == "content") {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) name = cursor.getString(idx)
                }
            }
        }
        return name ?: uri.lastPathSegment?.substringAfterLast('/') ?: "uploaded_dataset"
    }
}
