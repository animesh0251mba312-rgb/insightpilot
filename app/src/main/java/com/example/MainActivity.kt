package com.example

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Assessment
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.BusinessCenter
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material.icons.rounded.Assessment
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.BusinessCenter
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.UploadFile
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.ai.configureAppCheck
import com.example.ui.AiUiState
import com.example.ui.DashboardTab
import com.example.ui.DatasetUiState
import com.example.ui.InsightPilotViewModel
import com.example.ui.screens.BusinessInsightsTab
import com.example.ui.screens.DataProfileTab
import com.example.ui.screens.ParsingLoadingScreen
import com.example.ui.screens.QualityIssuesTab
import com.example.ui.screens.RecommendationsTab
import com.example.ui.screens.SheetPickerScreen
import com.example.ui.screens.UploadEmptyScreen
import com.example.ui.theme.InsightPilotTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Configure Firebase App Check with launch intent before any UI or Firebase operations
        configureAppCheck(this, intent)

        enableEdgeToEdge()
        setContent {
            InsightPilotTheme {
                InsightPilotApp()
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun InsightPilotApp(
    viewModel: InsightPilotViewModel = viewModel()
) {
    val context = LocalContext.current
    val datasetState by viewModel.datasetState.collectAsStateWithLifecycle()
    val aiState by viewModel.aiState.collectAsStateWithLifecycle()
    val selectedTab by viewModel.selectedTab.collectAsStateWithLifecycle()
    val businessGoal by viewModel.businessGoal.collectAsStateWithLifecycle()
    val exportBanner by viewModel.exportBannerMessage.collectAsStateWithLifecycle()

    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(exportBanner) {
        val msg = exportBanner ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(msg)
        viewModel.clearExportBanner()
    }

    val getContentFallbackLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri ->
        if (uri != null) {
            viewModel.onFilePicked(context, uri)
        }
    }

    val openFileLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            viewModel.onFilePicked(context, uri)
        }
    }

    val createReportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("text/markdown")
    ) { uri ->
        if (uri != null) {
            viewModel.exportReportToUri(context, uri)
        }
    }

    fun launchFilePicker() {
        try {
            openFileLauncher.launch(arrayOf("*/*"))
        } catch (_: Exception) {
            try {
                getContentFallbackLauncher.launch("*/*")
            } catch (_: Exception) {
                viewModel.resetToUpload()
            }
        }
    }

    // Handle system back cleanly when inside multi-sheet picker or secondary dashboard tabs
    BackHandler(enabled = datasetState is DatasetUiState.SheetPicker || (datasetState is DatasetUiState.Ready && selectedTab != DashboardTab.DATA_PROFILE)) {
        when (datasetState) {
            is DatasetUiState.SheetPicker -> viewModel.resetToUpload()
            is DatasetUiState.Ready -> viewModel.selectTab(DashboardTab.DATA_PROFILE)
            else -> Unit
        }
    }

    val readyState = datasetState as? DatasetUiState.Ready

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        contentWindowInsets = WindowInsets.safeDrawing,
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        topBar = {
            if (readyState != null) {
                TopAppBar(
                    title = {
                        Column {
                            Text(
                                text = readyState.profile.fileName,
                                style = MaterialTheme.typography.titleMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = "${readyState.profile.sheetName} • Score ${readyState.profile.healthScore.score}/100",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.surface
                    ),
                    actions = {
                        if (readyState.workbook.sheets.size > 1) {
                            IconButton(
                                onClick = { viewModel.reopenSheetPicker() },
                                modifier = Modifier.testTag("switch_sheet_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.SwapHoriz,
                                    contentDescription = "Switch workbook sheet"
                                )
                            }
                        }
                        IconButton(
                            onClick = { createReportLauncher.launch(viewModel.suggestedReportFileName()) },
                            modifier = Modifier.testTag("top_export_report_button")
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Download,
                                contentDescription = stringResource(R.string.export_report)
                            )
                        }
                        IconButton(
                            onClick = { viewModel.resetToUpload() },
                            modifier = Modifier.testTag("top_upload_new_button")
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.UploadFile,
                                contentDescription = stringResource(R.string.upload_new_file)
                            )
                        }
                    }
                )
            }
        },
        bottomBar = {
            if (readyState != null) {
                BoxWithConstraints {
                    if (maxWidth < 600.dp) {
                        DashboardBottomBar(
                            selectedTab = selectedTab,
                            issuesCount = readyState.profile.qualityIssues.size,
                            onSelectTab = viewModel::selectTab
                        )
                    }
                }
            }
        }
    ) { innerPadding ->
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            val isExpandedWidth = maxWidth >= 600.dp
            Row(modifier = Modifier.fillMaxSize()) {
                if (readyState != null && isExpandedWidth) {
                    DashboardNavigationRail(
                        selectedTab = selectedTab,
                        issuesCount = readyState.profile.qualityIssues.size,
                        onSelectTab = viewModel::selectTab
                    )
                }

                Box(modifier = Modifier.weight(1f).fillMaxHeight()) {
                    val attachedFiles = remember(context) { viewModel.listAttachedFiles(context) }
                    when (val state = datasetState) {
                        DatasetUiState.Empty -> {
                            UploadEmptyScreen(
                                errorMessage = null,
                                errorFileName = null,
                                attachedFiles = attachedFiles,
                                onUploadClick = { launchFilePicker() },
                                onAttachedFileClick = { fileName ->
                                    viewModel.onAssetFileSelected(context, fileName)
                                },
                                onPastedCsvSubmit = { csvText ->
                                    viewModel.onPastedCsvSubmitted(csvText)
                                },
                                onUrlSubmit = { url ->
                                    viewModel.onUrlSubmitted(url)
                                }
                            )
                        }
                        is DatasetUiState.Error -> {
                            UploadEmptyScreen(
                                errorMessage = state.message,
                                errorFileName = state.fileName,
                                attachedFiles = attachedFiles,
                                onUploadClick = { launchFilePicker() },
                                onAttachedFileClick = { fileName ->
                                    viewModel.onAssetFileSelected(context, fileName)
                                },
                                onPastedCsvSubmit = { csvText ->
                                    viewModel.onPastedCsvSubmitted(csvText)
                                },
                                onUrlSubmit = { url ->
                                    viewModel.onUrlSubmitted(url)
                                }
                            )
                        }
                        is DatasetUiState.Parsing -> {
                            ParsingLoadingScreen(fileName = state.fileName)
                        }
                        is DatasetUiState.SheetPicker -> {
                            SheetPickerScreen(
                                workbook = state.workbook,
                                onSheetSelected = { idx -> viewModel.selectSheet(state.workbook, idx) },
                                onPickAnotherFile = { launchFilePicker() }
                            )
                        }
                        is DatasetUiState.Ready -> {
                            when (selectedTab) {
                                DashboardTab.DATA_PROFILE -> DataProfileTab(profile = state.profile)
                                DashboardTab.QUALITY_ISSUES -> QualityIssuesTab(profile = state.profile)
                                DashboardTab.RECOMMENDATIONS -> RecommendationsTab(
                                    profile = state.profile,
                                    businessGoal = businessGoal,
                                    onBusinessGoalChange = viewModel::updateBusinessGoal,
                                    aiState = aiState,
                                    onRunAi = viewModel::runAiAdvisor
                                )
                                DashboardTab.BUSINESS_INSIGHTS -> BusinessInsightsTab(
                                    profile = state.profile,
                                    aiState = aiState,
                                    onRetryAi = viewModel::runAiAdvisor,
                                    onDownloadReport = {
                                        createReportLauncher.launch(viewModel.suggestedReportFileName())
                                    }
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DashboardBottomBar(
    selectedTab: DashboardTab,
    issuesCount: Int,
    onSelectTab: (DashboardTab) -> Unit
) {
    NavigationBar {
        DashboardTab.entries.forEach { tab ->
            val selected = tab == selectedTab
            NavigationBarItem(
                selected = selected,
                onClick = { onSelectTab(tab) },
                modifier = Modifier.testTag("nav_tab_${tab.name.lowercase()}"),
                icon = {
                    TabIcon(tab = tab, selected = selected, issuesCount = issuesCount)
                },
                label = {
                    Text(
                        text = tabShortLabel(tab),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            )
        }
    }
}

@Composable
private fun DashboardNavigationRail(
    selectedTab: DashboardTab,
    issuesCount: Int,
    onSelectTab: (DashboardTab) -> Unit
) {
    NavigationRail {
        DashboardTab.entries.forEach { tab ->
            val selected = tab == selectedTab
            NavigationRailItem(
                selected = selected,
                onClick = { onSelectTab(tab) },
                modifier = Modifier.testTag("rail_tab_${tab.name.lowercase()}"),
                icon = {
                    TabIcon(tab = tab, selected = selected, issuesCount = issuesCount)
                },
                label = {
                    Text(
                        text = tabShortLabel(tab),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            )
        }
    }
}

@Composable
private fun TabIcon(
    tab: DashboardTab,
    selected: Boolean,
    issuesCount: Int
) {
    val icon = when (tab) {
        DashboardTab.DATA_PROFILE -> if (selected) Icons.Rounded.Assessment else Icons.Outlined.Assessment
        DashboardTab.QUALITY_ISSUES -> if (selected) Icons.Rounded.WarningAmber else Icons.Outlined.WarningAmber
        DashboardTab.RECOMMENDATIONS -> if (selected) Icons.Rounded.AutoAwesome else Icons.Outlined.AutoAwesome
        DashboardTab.BUSINESS_INSIGHTS -> if (selected) Icons.Rounded.BusinessCenter else Icons.Outlined.BusinessCenter
    }
    if (tab == DashboardTab.QUALITY_ISSUES && issuesCount > 0) {
        BadgedBox(
            badge = {
                Badge { Text(text = "$issuesCount") }
            }
        ) {
            Icon(imageVector = icon, contentDescription = tab.title)
        }
    } else {
        Icon(imageVector = icon, contentDescription = tab.title)
    }
}

private fun tabShortLabel(tab: DashboardTab): String = when (tab) {
    DashboardTab.DATA_PROFILE -> "Profile"
    DashboardTab.QUALITY_ISSUES -> "Quality"
    DashboardTab.RECOMMENDATIONS -> "AI Advisor"
    DashboardTab.BUSINESS_INSIGHTS -> "Insights"
}
