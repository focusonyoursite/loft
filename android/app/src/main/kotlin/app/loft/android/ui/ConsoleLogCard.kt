package app.loft.android.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.loft.android.core.LoftLog
import app.loft.android.core.LogEntry
import app.loft.android.core.LogLevel
import app.loft.android.core.LogVerbosity
import app.loft.android.core.NetworkMode
import app.loft.android.ui.theme.LoftTokens
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.delay

private val ConsoleTimeFormatter: DateTimeFormatter =
    DateTimeFormatter.ofPattern("HH:mm:ss.SSS").withZone(ZoneId.systemDefault())

data class ConsoleSystemInfo(
    val deviceModel: String,
    val sdkInt: Int,
    val appVersion: String,
    val heapUsedMb: Long,
    val heapMaxMb: Long,
    val profileName: String,
    val profileId: String,
    val networkMode: NetworkMode,
    val accessibilityConnected: Boolean,
    val wakewordPhrase: String,
    val wakewordEnabled: Boolean,
    val perfSummary: String? = null,
) {
    fun toExportHeader(): String = LoftLog.systemInfoSummary(
        deviceModel = deviceModel,
        sdkInt = sdkInt,
        appVersion = appVersion,
        profileId = profileId,
        networkMode = networkMode.name,
        accessibilityConnected = accessibilityConnected,
        wakewordPhrase = wakewordPhrase,
        wakewordEnabled = wakewordEnabled,
    )
}

/**
 * IDE-grade Console Log card with segmented verbosity control, live error/warn counters,
 * collapsible system info rows, syntax-highlighted terminal well, and an unclipped 2-row action bar.
 */
@Composable
fun ConsoleLogCard(
    entries: List<LogEntry>,
    verbosity: LogVerbosity,
    systemInfo: ConsoleSystemInfo,
    saveStatusMessage: String? = null,
    onVerbosityChange: (LogVerbosity) -> Unit,
    onSaveLog: () -> Unit,
    onShareLog: () -> Unit,
    onCopyLog: () -> Unit,
    onRefresh: () -> Unit,
    onClear: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var systemInfoExpanded by rememberSaveable { mutableStateOf(false) }
    var copiedBadgeVisible by remember { mutableStateOf(false) }

    val filteredEntries = remember(entries, verbosity) {
        LoftLog.filterByVerbosity(entries, verbosity)
    }
    val errorCount = remember(filteredEntries) {
        filteredEntries.count { it.level == LogLevel.ERROR }
    }
    val warnCount = remember(filteredEntries) {
        filteredEntries.count { it.level == LogLevel.WARN }
    }

    LaunchedEffect(copiedBadgeVisible) {
        if (copiedBadgeVisible) {
            delay(2_200L)
            copiedBadgeVisible = false
        }
    }

    LoftCard(modifier = modifier) {
        LoftSectionHeader(
            eyebrow = "DIAGNOSTIEK",
            title = "Console Log",
            trailing = {
                if (copiedBadgeVisible) {
                    LoftStatusPill(
                        label = "Gekopieerd",
                        dotColor = LoftTokens.Ok,
                        borderColor = LoftTokens.OkHairline,
                        fillColor = LoftTokens.OkSoft,
                    )
                } else {
                    LoftStatusPill(
                        label = "${filteredEntries.size} regels",
                        dotColor = when {
                            errorCount > 0 -> LoftTokens.Stop
                            warnCount > 0 -> LoftTokens.Warn
                            else -> LoftTokens.SignalEmerald
                        },
                    )
                }
            },
        )

        // Compact live telemetry counter row + segmented Basis / Pro / Nerd control
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = buildAnnotatedString {
                    withStyle(
                        SpanStyle(
                            color = if (errorCount > 0) LoftTokens.Stop else LoftTokens.Text3,
                            fontWeight = if (errorCount > 0) FontWeight.SemiBold else FontWeight.Normal,
                        ),
                    ) {
                        append("E:$errorCount")
                    }
                    withStyle(SpanStyle(color = LoftTokens.Text3)) {
                        append("  ·  ")
                    }
                    withStyle(
                        SpanStyle(
                            color = if (warnCount > 0) LoftTokens.Warn else LoftTokens.Text3,
                            fontWeight = if (warnCount > 0) FontWeight.SemiBold else FontWeight.Normal,
                        ),
                    ) {
                        append("W:$warnCount")
                    }
                },
                fontFamily = FontFamily.Monospace,
                fontSize = 12.sp,
            )
            Text(
                text = if (verbosity != LogVerbosity.BASIS && !systemInfo.perfSummary.isNullOrBlank()) {
                    "${systemInfo.perfSummary}  ·  ${systemInfo.heapUsedMb}/${systemInfo.heapMaxMb} MB"
                } else {
                    "${systemInfo.heapUsedMb}/${systemInfo.heapMaxMb} MB heap"
                },
                color = LoftTokens.Text3,
                fontFamily = FontFamily.Monospace,
                fontSize = 12.sp,
            )
        }

        LoftSegmentedControl(
            options = LogVerbosity.entries.map { it to it.label },
            selected = verbosity,
            onSelect = onVerbosityChange,
        )

        // Collapsible IDE System Info card with structured key-value rows
        Surface(
            onClick = { systemInfoExpanded = !systemInfoExpanded },
            shape = RoundedCornerShape(12.dp),
            color = LoftTokens.Well,
            border = BorderStroke(1.dp, LoftTokens.Hairline),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = if (systemInfoExpanded) "▾ Systeeminfo" else "▸ Systeeminfo",
                        color = LoftTokens.Ice,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                    )
                    Text(
                        text = "${systemInfo.deviceModel} · SDK ${systemInfo.sdkInt}",
                        modifier = Modifier.weight(1f),
                        color = LoftTokens.Text3,
                        fontSize = 12.sp,
                        fontFamily = FontFamily.Monospace,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (systemInfoExpanded) {
                    HorizontalDivider(color = LoftTokens.Hairline)
                    SystemInfoRow("App", "Loft Android v${systemInfo.appVersion}")
                    SystemInfoRow("Profiel", "${systemInfo.profileName} (${systemInfo.profileId})")
                    SystemInfoRow("Netwerk", "${systemInfo.networkMode.name} · ${systemInfo.networkMode.label}")
                    SystemInfoRow(
                        "Toegankelijkheid",
                        if (systemInfo.accessibilityConnected) "Verbonden" else "Uitgeschakeld",
                    )
                    SystemInfoRow(
                        "Wakeword",
                        "\"${systemInfo.wakewordPhrase}\" (${if (systemInfo.wakewordEnabled) "aan" else "uit"})",
                    )
                }
            }
        }

        // Deep obsidian terminal viewport with horizontal + vertical scroll
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 150.dp, max = 300.dp),
            shape = RoundedCornerShape(12.dp),
            color = LoftTokens.Terminal,
            border = BorderStroke(1.dp, LoftTokens.Hairline),
        ) {
            if (filteredEntries.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                ) {
                    Text(
                        text = "Geen logregels voor niveau ${verbosity.label}.",
                        color = LoftTokens.Text3,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 12.sp,
                    )
                }
            } else {
                val vScroll = rememberScrollState()
                val hScroll = rememberScrollState()
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(vScroll)
                        .horizontalScroll(hScroll)
                        .padding(horizontal = 10.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    filteredEntries.asReversed().forEach { entry ->
                        Text(
                            text = formatHighlightedLogEntry(entry),
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.5.sp,
                            lineHeight = 16.sp,
                            softWrap = false,
                        )
                    }
                }
            }
        }

        if (!saveStatusMessage.isNullOrBlank()) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(10.dp),
                color = LoftTokens.OkSoft,
                border = BorderStroke(1.dp, LoftTokens.OkHairline),
            ) {
                Text(
                    text = saveStatusMessage,
                    color = LoftTokens.Ok,
                    fontSize = 13.sp,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                )
            }
        }

        // Balanced 2-row action bar: every button guaranteed 100% unclipped on 360dp-412dp screens
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                LoftSecondaryButton(
                    text = "Opslaan",
                    onClick = onSaveLog,
                    accent = true,
                    height = 40.dp,
                    modifier = Modifier.weight(1f),
                )
                LoftSecondaryButton(
                    text = "Delen",
                    onClick = onShareLog,
                    height = 40.dp,
                    modifier = Modifier.weight(1f),
                )
                LoftSecondaryButton(
                    text = "Kopieer",
                    onClick = {
                        onCopyLog()
                        copiedBadgeVisible = true
                    },
                    height = 40.dp,
                    modifier = Modifier.weight(1f),
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                LoftSecondaryButton(
                    text = "Ververs",
                    onClick = onRefresh,
                    height = 40.dp,
                    modifier = Modifier.weight(1f),
                )
                LoftSecondaryButton(
                    text = "Wis log",
                    onClick = onClear,
                    height = 40.dp,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun SystemInfoRow(key: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = key,
            color = LoftTokens.Text3,
            fontSize = 12.sp,
            fontFamily = FontFamily.Monospace,
            modifier = Modifier.weight(0.38f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = value,
            color = LoftTokens.Text2,
            fontSize = 12.sp,
            fontFamily = FontFamily.Monospace,
            modifier = Modifier.weight(0.62f),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

internal fun formatHighlightedLogEntry(entry: LogEntry): AnnotatedString {
    val time = ConsoleTimeFormatter.format(Instant.ofEpochMilli(entry.timestampMs))
    val levelColor = when (entry.level) {
        LogLevel.ERROR -> LoftTokens.Stop
        LogLevel.WARN -> LoftTokens.Warn
        LogLevel.INFO -> LoftTokens.Ok
        LogLevel.DEBUG -> LoftTokens.Ice
        LogLevel.TRACE -> LoftTokens.Trace
    }
    return buildAnnotatedString {
        withStyle(SpanStyle(color = LoftTokens.Text3)) {
            append(time)
            append(' ')
        }
        withStyle(SpanStyle(color = levelColor, fontWeight = FontWeight.SemiBold)) {
            append('[')
            append(entry.level.name.padEnd(5))
            append("] ")
        }
        withStyle(SpanStyle(color = LoftTokens.SignalEmerald)) {
            append('[')
            append(entry.tag)
            append("] ")
        }
        withStyle(SpanStyle(color = LoftTokens.Text)) {
            append(LoftLog.sanitize(entry.message))
        }
    }
}
