package com.iamfaizankhalid.mithaq

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings as AndroidSettings
import android.util.Base64
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.os.Bundle
import android.app.KeyguardManager
import android.hardware.biometrics.BiometricPrompt
import android.os.CancellationSignal
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.compose.runtime.DisposableEffect
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.iamfaizankhalid.mithaq.core.AppConnectionView
import com.iamfaizankhalid.mithaq.core.AppView
import com.iamfaizankhalid.mithaq.core.ConnectionOptions
import com.iamfaizankhalid.mithaq.core.PhotoSyncMode
import com.iamfaizankhalid.mithaq.core.ContactGroupView
import com.iamfaizankhalid.mithaq.core.ContactView
import com.iamfaizankhalid.mithaq.core.device.DeviceKind
import com.iamfaizankhalid.mithaq.core.DiagCheck
import com.iamfaizankhalid.mithaq.core.DiagStatus
import com.iamfaizankhalid.mithaq.core.PathView
import com.iamfaizankhalid.mithaq.core.EngineSnapshot
import com.iamfaizankhalid.mithaq.core.MithaqEngine
import com.iamfaizankhalid.mithaq.core.net.NatConfidence
import com.iamfaizankhalid.mithaq.core.net.StunServer
import com.iamfaizankhalid.mithaq.core.contacts.AddContactResult
import com.iamfaizankhalid.mithaq.core.contacts.InviteCode
import com.iamfaizankhalid.mithaq.core.identity.IdentityBackup
import com.iamfaizankhalid.mithaq.sdk.MithaqSdk
import com.iamfaizankhalid.mithaq.service.MithaqNotifier
import com.iamfaizankhalid.mithaq.service.MithaqService
import com.iamfaizankhalid.mithaq.service.RequestPopup
import com.iamfaizankhalid.mithaq.core.session.Reachability
import com.iamfaizankhalid.mithaq.core.transport.BleTransport
import com.iamfaizankhalid.mithaq.ui.BrandLink
import com.iamfaizankhalid.mithaq.ui.BrandMark
import com.iamfaizankhalid.mithaq.ui.MithaqTheme
import com.iamfaizankhalid.mithaq.ui.QrCodeImage
import com.iamfaizankhalid.mithaq.ui.QrScannerDialog
import com.iamfaizankhalid.mithaq.ui.noRippleClickable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import java.text.SimpleDateFormat
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.io.File
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

// The connection test screen and its rows.

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DiagnosticsScreen(engine: MithaqEngine, onDismiss: () -> Unit) {
    // Seed every row up front so the screen is useful immediately; each row
    // turns from a spinner into its result as that check finishes.
    val checksFlow = remember { MutableStateFlow(engine.diagnosticPlan()) }
    val checks by checksFlow.collectAsStateWithLifecycle()
    var running by remember { mutableStateOf(true) }
    var lastRunAt by remember { mutableStateOf<Long?>(null) }
    var pullRefreshing by remember { mutableStateOf(false) }
    // The age in the summary is re-rendered every few seconds so it stays
    // honest while the screen is open.
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    // A group starts open while it is running or has a problem, and folds away
    // once everything in it passes. A tap overrides that.
    val groupOpen = remember { mutableStateMapOf<String, Boolean>() }
    val scope = rememberCoroutineScope()

    fun startChecks() {
        running = true
        checksFlow.value = engine.diagnosticPlan()
        scope.launch {
            try {
                checksFlow.value = engine.runDiagnostics { checksFlow.value = it }
            } finally {
                running = false
                lastRunAt = System.currentTimeMillis()
            }
        }
    }

    fun runChecks() {
        if (running) return
        startChecks()
    }

    LaunchedEffect(Unit) { startChecks() }
    LaunchedEffect(Unit) {
        while (true) {
            delay(5_000)
            now = System.currentTimeMillis()
        }
    }
    LaunchedEffect(running) {
        if (!running) pullRefreshing = false
    }

    androidx.compose.ui.window.Dialog(
        onDismissRequest = onDismiss,
        properties = FullScreenDialogProps,
    ) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.fillMaxSize().safeDrawingPadding()) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = onDismiss) {
                        Icon(painterResource(R.drawable.ic_arrow_back), contentDescription = "Back")
                    }
                    Text(
                        "Connection test",
                        style = MaterialTheme.typography.titleLarge,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = { runChecks() }, enabled = !running) {
                        Icon(
                            Icons.Filled.Refresh,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(4.dp))
                        Text("Re-run")
                    }
                }
                PullToRefreshBox(
                    isRefreshing = pullRefreshing,
                    onRefresh = {
                        if (running) {
                            pullRefreshing = false
                        } else {
                            pullRefreshing = true
                            runChecks()
                        }
                    },
                    modifier = Modifier.fillMaxSize(),
                ) {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(
                            start = 16.dp,
                            end = 16.dp,
                            top = 8.dp,
                            bottom = 24.dp,
                        ),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        item {
                            DiagnosticSummary(
                                checks = checks,
                                running = running,
                                lastRunAt = lastRunAt,
                                now = now,
                            )
                        }
                        checks.map { it.group }.distinct().forEach { group ->
                            val groupChecks = checks.filter { it.group == group }
                            val status = diagnosticGroupStatus(groupChecks)
                            val open = groupOpen[group] ?: (
                                status == DiagStatus.RUNNING ||
                                    status == DiagStatus.WARN ||
                                    status == DiagStatus.FAIL
                                )
                            item(group) {
                                DiagnosticGroupCard(
                                    group = group,
                                    checks = groupChecks,
                                    status = status,
                                    expanded = open,
                                    onToggle = { groupOpen[group] = !open },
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
internal fun DiagnosticSummary(
    checks: List<DiagCheck>,
    running: Boolean,
    lastRunAt: Long?,
    now: Long,
) {
    val passes = checks.count { it.status == DiagStatus.PASS }
    val warnings = checks.count { it.status == DiagStatus.WARN }
    val failures = checks.count { it.status == DiagStatus.FAIL }
    val skipped = checks.count { it.status == DiagStatus.SKIP }
    val overall = diagnosticOverallStatus(checks, running)
    val tint = diagnosticTint(overall)
    val title = when {
        running -> "Running checks…"
        failures > 0 -> "$failures ${if (failures == 1) "failure" else "failures"}"
        warnings > 0 -> "$warnings ${if (warnings == 1) "warning" else "warnings"}"
        overall == DiagStatus.SKIP -> "All checks skipped"
        else -> "All checks passed"
    }
    val counts = buildString {
        append("$passes pass · $warnings warn · $failures fail")
        if (skipped > 0) append(" · $skipped skipped")
    }
    val subtitle = lastRunAt
        ?.takeIf { !running }
        ?.let { "$counts · ${diagnosticAge(it, now)}" }
        ?: counts
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = tint.copy(alpha = 0.10f),
        border = BorderStroke(0.8.dp, tint.copy(alpha = 0.45f)),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (running) {
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    strokeWidth = 2.dp,
                    color = tint,
                )
            } else {
                DiagnosticStatusIcon(overall, iconSize = 20.dp)
            }
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    title,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Bold,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
internal fun DiagnosticGroupCard(
    group: String,
    checks: List<DiagCheck>,
    status: Int,
    expanded: Boolean,
    onToggle: () -> Unit,
) {
    Card(
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(
            1.dp,
            MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f),
        ),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        ),
    ) {
        Column(Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier.fillMaxWidth()
                    .clickable(onClick = onToggle)
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (status == DiagStatus.RUNNING) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(14.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    Box(
                        Modifier
                            .size(10.dp)
                            .background(diagnosticTint(status), CircleShape),
                    )
                }
                Spacer(Modifier.width(10.dp))
                Text(
                    group,
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.weight(1f),
                )
                Icon(
                    Icons.Filled.KeyboardArrowDown,
                    contentDescription = if (expanded) "Collapse" else "Expand",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .size(20.dp)
                        .rotate(if (expanded) 180f else 0f),
                )
            }
            AnimatedVisibility(
                visible = expanded,
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut(),
            ) {
                Column(Modifier.fillMaxWidth()) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    checks.forEachIndexed { index, check ->
                        if (index > 0) {
                            HorizontalDivider(
                                color = MaterialTheme.colorScheme.outlineVariant
                                    .copy(alpha = 0.5f),
                            )
                        }
                        DiagnosticRow(check)
                    }
                }
            }
        }
    }
}

@Composable
internal fun DiagnosticRow(check: DiagCheck) {
    var expanded by remember(check.label) { mutableStateOf(false) }
    val expandable = check.detail.length > 72
    Row(
        modifier = Modifier.fillMaxWidth()
            .then(
                if (expandable) {
                    Modifier.clickable { expanded = !expanded }
                } else {
                    Modifier
                },
            )
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Box(Modifier.width(26.dp)) { DiagnosticStatusIcon(check.status) }
        Column(Modifier.weight(1f)) {
            Text(
                check.label,
                style = MaterialTheme.typography.bodyMedium,
                color = if (check.status == DiagStatus.SKIP) {
                    MaterialTheme.colorScheme.onSurfaceVariant
                } else {
                    MaterialTheme.colorScheme.onSurface
                },
            )
            if (check.detail.isNotEmpty()) {
                Text(
                    check.detail,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = if (expanded) Int.MAX_VALUE else 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
        }
        if (expandable) {
            Icon(
                Icons.Filled.KeyboardArrowDown,
                contentDescription = if (expanded) "Collapse" else "Expand",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .size(18.dp)
                    .rotate(if (expanded) 180f else 0f),
            )
        }
    }
}

@Composable
internal fun DiagnosticStatusIcon(status: Int, iconSize: Dp = 18.dp) {
    when (status) {
        DiagStatus.RUNNING -> CircularProgressIndicator(
            modifier = Modifier.size(iconSize - 2.dp),
            strokeWidth = 2.dp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        DiagStatus.PASS -> Icon(
            Icons.Filled.CheckCircle,
            contentDescription = null,
            tint = ActivePathGreen,
            modifier = Modifier.size(iconSize),
        )
        DiagStatus.WARN -> Icon(
            Icons.Filled.Warning,
            contentDescription = null,
            tint = StandbyPathAmber,
            modifier = Modifier.size(iconSize),
        )
        DiagStatus.FAIL -> Icon(
            Icons.Filled.Close,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.error,
            modifier = Modifier.size(iconSize),
        )
        else -> Text(
            "–",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
internal fun diagnosticTint(status: Int): Color = when (status) {
    DiagStatus.PASS -> ActivePathGreen
    DiagStatus.WARN -> StandbyPathAmber
    DiagStatus.FAIL -> MaterialTheme.colorScheme.error
    else -> MaterialTheme.colorScheme.onSurfaceVariant
}

internal fun diagnosticOverallStatus(checks: List<DiagCheck>, running: Boolean): Int = when {
    running || checks.isEmpty() -> DiagStatus.RUNNING
    checks.any { it.status == DiagStatus.FAIL } -> DiagStatus.FAIL
    checks.any { it.status == DiagStatus.WARN } -> DiagStatus.WARN
    checks.any { it.status == DiagStatus.RUNNING } -> DiagStatus.RUNNING
    checks.any { it.status == DiagStatus.PASS } -> DiagStatus.PASS
    else -> DiagStatus.SKIP
}

internal fun diagnosticGroupStatus(checks: List<DiagCheck>): Int = when {
    checks.isEmpty() -> DiagStatus.RUNNING
    checks.any { it.status == DiagStatus.FAIL } -> DiagStatus.FAIL
    checks.any { it.status == DiagStatus.WARN } -> DiagStatus.WARN
    checks.any { it.status == DiagStatus.RUNNING } -> DiagStatus.RUNNING
    checks.all { it.status == DiagStatus.SKIP } -> DiagStatus.SKIP
    else -> DiagStatus.PASS
}

internal fun diagnosticAge(epochMs: Long, now: Long): String {
    val seconds = ((now - epochMs) / 1000).coerceAtLeast(0)
    return when {
        seconds < 5 -> "just now"
        seconds < 60 -> "${seconds}s ago"
        seconds < 3_600 -> "${seconds / 60}m ago"
        else -> "${seconds / 3_600}h ago"
    }
}
