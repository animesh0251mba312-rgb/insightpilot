package com.example.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.DataProfiler
import com.example.domain.ColumnDataType
import com.example.domain.ColumnProfile
import com.example.domain.DatasetProfile
import com.example.domain.QualityIssue
import com.example.domain.QualitySeverity
import com.example.ui.components.CategoryFrequencyBars
import com.example.ui.components.ColumnTypeBreakdownChart
import com.example.ui.components.CorrelationBarChart
import com.example.ui.components.HealthScoreGauge
import com.example.ui.components.HistogramMiniChart
import com.example.ui.components.MissingnessBarChart
import com.example.ui.theme.IndigoSecondary
import com.example.ui.theme.StatusError
import com.example.ui.theme.StatusErrorLight
import com.example.ui.theme.StatusInfo
import com.example.ui.theme.StatusInfoLight
import com.example.ui.theme.StatusSuccess
import com.example.ui.theme.StatusSuccessLight
import com.example.ui.theme.StatusWarning
import com.example.ui.theme.StatusWarningLight
import com.example.ui.theme.TealPrimary
import java.util.Locale

@Composable
fun DataProfileTab(
    profile: DatasetProfile,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter
    ) {
        var expandAllColumns by remember(profile.fileName, profile.sheetName) { mutableStateOf(false) }

        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 840.dp),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            item {
                KpiSummaryGrid(profile)
            }

            item {
                SectionCard(title = "Column Types Breakdown") {
                    ColumnTypeBreakdownChart(columns = profile.columns)
                }
            }

            item {
                SectionCard(title = "Missing Values by Column") {
                    MissingnessBarChart(columns = profile.columns)
                }
            }

            item {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Column Profiles (${profile.columns.size})",
                        style = MaterialTheme.typography.titleMedium
                    )
                    TextButton(
                        onClick = { expandAllColumns = !expandAllColumns },
                        modifier = Modifier.testTag("toggle_expand_all_columns")
                    ) {
                        Text(text = if (expandAllColumns) "Collapse All" else "Expand All")
                    }
                }
            }

            items(profile.columns, key = { "${it.index}_${it.name}" }) { col ->
                ColumnProfileCard(column = col, forceExpanded = expandAllColumns)
            }

            item {
                MaskedPreviewCard(profile = profile)
            }
        }
    }
}

@Composable
private fun KpiSummaryGrid(profile: DatasetProfile) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            KpiTile(
                label = "Total Rows",
                value = "${profile.rowCount}",
                sub = "${profile.nonEmptyRowCount} populated",
                modifier = Modifier.weight(1f)
            )
            KpiTile(
                label = "Columns",
                value = "${profile.columnCount}",
                sub = profile.format.label,
                modifier = Modifier.weight(1f)
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            KpiTile(
                label = "Missing Cells",
                value = String.format(Locale.US, "%.1f%%", profile.overallMissingRate * 100),
                sub = "${profile.completelyEmptyRowCount} blank rows",
                modifier = Modifier.weight(1f)
            )
            KpiTile(
                label = "Duplicates",
                value = "${profile.duplicateRowCount}",
                sub = String.format(Locale.US, "%.1f%% of populated", profile.duplicateRowRate * 100),
                modifier = Modifier.weight(1f)
            )
        }
    }
}

@Composable
private fun KpiTile(
    label: String,
    value: String,
    sub: String,
    modifier: Modifier = Modifier
) {
    Card(
        shape = MaterialTheme.shapes.medium,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        modifier = modifier
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = value,
                style = MaterialTheme.typography.headlineSmall,
                color = MaterialTheme.colorScheme.onSurface,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = sub,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ColumnProfileCard(
    column: ColumnProfile,
    forceExpanded: Boolean = false
) {
    var expanded by remember(column.index, forceExpanded) { mutableStateOf(forceExpanded) }

    Card(
        shape = MaterialTheme.shapes.medium,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        modifier = Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.medium)
            .clickable { expanded = !expanded }
            .testTag("column_card_${column.index}")
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .minimumInteractiveComponentSize(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = column.name,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        PillTag(
                            text = column.dataType.label,
                            container = MaterialTheme.colorScheme.primaryContainer,
                            content = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                        PillTag(
                            text = "${column.uniqueCount} unique",
                            container = MaterialTheme.colorScheme.surfaceVariant,
                            content = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        if (column.missingCount > 0) {
                            PillTag(
                                text = String.format(Locale.US, "%.0f%% missing", column.missingRate * 100),
                                container = if (column.missingRate >= 0.3) StatusWarningLight else MaterialTheme.colorScheme.surfaceVariant,
                                content = if (column.missingRate >= 0.3) StatusWarning else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        if (column.isIdCandidate) {
                            PillTag("ID Flag", StatusInfoLight, StatusInfo)
                        }
                        if (column.isConstant) {
                            PillTag("Constant", StatusWarningLight, StatusWarning)
                        }
                        if (column.isImbalanced) {
                            PillTag("Imbalanced", StatusErrorLight, StatusError)
                        }
                    }
                }
                Icon(
                    imageVector = if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                    contentDescription = if (expanded) "Collapse column details" else "Expand column details",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            AnimatedVisibility(visible = expanded) {
                Column(modifier = Modifier.padding(top = 12.dp)) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    Spacer(modifier = Modifier.height(10.dp))

                    val stats = column.numericStats
                    if (stats != null && (column.dataType == ColumnDataType.NUMERIC_INT || column.dataType == ColumnDataType.NUMERIC_DECIMAL)) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            StatChip("Min", DataProfiler.formatCompact(stats.min))
                            StatChip("Q1", DataProfiler.formatCompact(stats.q1))
                            StatChip("Median", DataProfiler.formatCompact(stats.median))
                            StatChip("Mean", DataProfiler.formatCompact(stats.mean))
                            StatChip("Q3", DataProfiler.formatCompact(stats.q3))
                            StatChip("Max", DataProfiler.formatCompact(stats.max))
                            StatChip("StdDev", DataProfiler.formatCompact(stats.stdDev))
                            StatChip("Outliers", "${stats.outlierCount}")
                        }
                        if (stats.histogramBins.isNotEmpty()) {
                            Spacer(modifier = Modifier.height(12.dp))
                            HistogramMiniChart(bins = stats.histogramBins)
                        }
                    } else if (column.topValues.isNotEmpty()) {
                        Text(
                            text = "Top Values",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        CategoryFrequencyBars(topValues = column.topValues)
                    } else {
                        Text(
                            text = "No non-missing values in this column.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun StatChip(label: String, value: String) {
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = MaterialTheme.colorScheme.surfaceVariant
    ) {
        Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = value,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold
            )
        }
    }
}

@Composable
private fun MaskedPreviewCard(profile: DatasetProfile) {
    SectionCard(title = "Sample Preview (PII Masked)") {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(8.dp))
                .background(MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f))
                .padding(10.dp)
        ) {
            Icon(
                imageVector = Icons.Rounded.Lock,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(16.dp)
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = "${profile.maskedFieldsCount} PII field(s) (names, emails, phones) scrubbed before AI analysis.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface
            )
        }

        Spacer(modifier = Modifier.height(10.dp))

        if (profile.maskedSampleRows.isEmpty()) {
            Text(
                text = "No populated data rows to preview.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        } else {
            val headers = profile.columns.map { it.name }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(8.dp))
            ) {
                Row(
                    modifier = Modifier
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                        .padding(vertical = 8.dp, horizontal = 10.dp)
                ) {
                    headers.forEach { h ->
                        Text(
                            text = h,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .width(124.dp)
                                .padding(end = 8.dp)
                        )
                    }
                }
                profile.maskedSampleRows.forEachIndexed { idx, rowMap ->
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    Row(
                        modifier = Modifier
                            .background(
                                if (idx % 2 == 0) MaterialTheme.colorScheme.surface
                                else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)
                            )
                            .padding(vertical = 8.dp, horizontal = 10.dp)
                    ) {
                        headers.forEach { h ->
                            val cell = rowMap[h].orEmpty().ifBlank { "—" }
                            Text(
                                text = cell,
                                style = MaterialTheme.typography.bodySmall,
                                color = if (cell.startsWith("[MASKED_")) IndigoSecondary else MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier
                                    .width(124.dp)
                                    .padding(end = 8.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun QualityIssuesTab(
    profile: DatasetProfile,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 840.dp),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            item {
                val health = profile.healthScore
                Card(
                    shape = MaterialTheme.shapes.large,
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(18.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(
                            text = "Data Health Score",
                            style = MaterialTheme.typography.titleLarge,
                            modifier = Modifier.align(Alignment.Start)
                        )
                        Spacer(modifier = Modifier.height(12.dp))
                        HealthScoreGauge(
                            score = health.score,
                            gradeLabel = health.gradeLabel
                        )
                        Spacer(modifier = Modifier.height(12.dp))
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(12.dp)) {
                                Text(
                                    text = "Scoring Formula",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.primary
                                )
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    text = health.formulaText,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                        }
                        Spacer(modifier = Modifier.height(10.dp))
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            PenaltyPill("Completeness", "-${health.completenessPenalty}")
                            PenaltyPill("Duplicates", "-${health.duplicatePenalty}")
                            PenaltyPill("Structural", "-${health.structuralPenalty}")
                            PenaltyPill("Corr/Imbalance", "-${health.redundancyPenalty}")
                        }
                    }
                }
            }

            if (profile.correlatedPairs.isNotEmpty()) {
                item {
                    SectionCard(title = "Highly Correlated Features (|r| >= 0.75)") {
                        CorrelationBarChart(pairs = profile.correlatedPairs)
                    }
                }
            }

            item {
                Text(
                    text = "Detected Issues (${profile.qualityIssues.size})",
                    style = MaterialTheme.typography.titleMedium
                )
            }

            if (profile.qualityIssues.isEmpty()) {
                item {
                    Card(
                        shape = MaterialTheme.shapes.medium,
                        colors = CardDefaults.cardColors(containerColor = StatusSuccessLight),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(16.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.CheckCircle,
                                contentDescription = "Healthy dataset",
                                tint = StatusSuccess
                            )
                            Spacer(modifier = Modifier.width(12.dp))
                            Text(
                                text = "No material data quality issues flagged! This dataset is clean and analysis-ready.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = Color(0xFF064E3B)
                            )
                        }
                    }
                }
            } else {
                items(profile.qualityIssues, key = { it.id }) { issue ->
                    QualityIssueCard(issue = issue)
                }
            }
        }
    }
}

@Composable
private fun PenaltyPill(label: String, penalty: String) {
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = MaterialTheme.colorScheme.surfaceVariant
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "$label: ",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = penalty,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Bold,
                color = if (penalty == "-0") StatusSuccess else StatusWarning
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun QualityIssueCard(issue: QualityIssue) {
    val (bg, fg, icon) = when (issue.severity) {
        QualitySeverity.CRITICAL -> Triple(StatusErrorLight, StatusError, Icons.Rounded.ErrorOutline)
        QualitySeverity.WARNING -> Triple(StatusWarningLight, StatusWarning, Icons.Rounded.WarningAmber)
        QualitySeverity.INFO -> Triple(StatusInfoLight, StatusInfo, Icons.Rounded.Info)
    }

    Card(
        shape = MaterialTheme.shapes.medium,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = bg,
                    modifier = Modifier.size(34.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = icon,
                            contentDescription = issue.severity.label,
                            tint = fg,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
                Spacer(modifier = Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = issue.title,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = "${issue.severity.label} • ${issue.category.label}",
                        style = MaterialTheme.typography.labelSmall,
                        color = fg
                    )
                }
                PillTag(issue.metricValue, bg, fg)
            }
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = issue.description,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (issue.affectedColumns.isNotEmpty()) {
                Spacer(modifier = Modifier.height(8.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    issue.affectedColumns.take(8).forEach { col ->
                        PillTag(
                            text = col,
                            container = MaterialTheme.colorScheme.surfaceVariant,
                            content = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun SectionCard(
    title: String,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    Card(
        shape = MaterialTheme.shapes.medium,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        modifier = modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
            Spacer(modifier = Modifier.height(12.dp))
            content()
        }
    }
}

@Composable
fun PillTag(
    text: String,
    container: Color,
    content: Color
) {
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = container
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = content,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}
