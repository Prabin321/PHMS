package com.phms.app

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

// Logged-in landing page. Future teammate modules have disabled menu entries until integrated.
@Composable
internal fun AuthenticatedScreen(
    onLogout: () -> Unit,
    onInteraction: () -> Unit,
    onVitalSigns: () -> Unit,
    onMedication: () -> Unit = {},
    onCommunication: () -> Unit = {},
    onEmergencyContacts: () -> Unit = {},
    onAlerts: () -> Unit,
    onDoctors: () -> Unit,
    onDiet: () -> Unit,
    onNotes: () -> Unit,
    onSearch: () -> Unit,
    onAppointments: () -> Unit = {},
    onAddMedicineType: () -> Unit,
    onEditRecords: () -> Unit,
    onExportData: () -> Unit,
    onCloudBackup: () -> Unit,
    onSettings: () -> Unit
) {
    val drawer = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    var confirmLogout by remember { mutableStateOf(false) }
    var showContent by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { showContent = true }
    val menuOpen = drawer.targetValue == DrawerValue.Open
    val menuRotation by animateFloatAsState(
        targetValue = if (menuOpen) 90f else 0f,
        animationSpec = tween(220), label = "Menu icon rotation"
    )
    val menuTint by animateColorAsState(
        targetValue = if (menuOpen) MaterialTheme.colorScheme.secondary
        else MaterialTheme.colorScheme.primary,
        animationSpec = tween(220), label = "Menu icon tint"
    )

    fun go(action: () -> Unit) {
        onInteraction()
        scope.launch {
            drawer.close()
            action()
        }
    }
    val requestLogout = {
        onInteraction()
        confirmLogout = true
    }
    BackHandler(enabled = drawer.currentValue == DrawerValue.Closed && !confirmLogout) {
        requestLogout()
    }
    if (confirmLogout) {
        AlertDialog(
            onDismissRequest = { confirmLogout = false },
            title = { Text("Log out?") },
            text = { Text("You will need to sign in again to see your records.") },
            confirmButton = { TextButton(onClick = onLogout) { Text("Logout") } },
            dismissButton = { TextButton(onClick = { confirmLogout = false }) { Text("Cancel") } }
        )
    }

    ModalNavigationDrawer(
        drawerState = drawer,
        drawerContent = {
            ModalDrawerSheet {
                Column(
                    Modifier
                        .background(
                            Brush.verticalGradient(
                                listOf(
                                    MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.54f),
                                    MaterialTheme.colorScheme.surface,
                                    MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.46f)
                                )
                            )
                        )
                        .verticalScroll(rememberScrollState())
                        .padding(vertical = 18.dp)
                ) {
                    AnimatedVisibility(
                        visible = menuOpen,
                        enter = fadeIn(tween(250)) +
                            slideInVertically(tween(260), initialOffsetY = { -it / 5 })
                    ) {
                        Text(
                            "PHMS", style = MaterialTheme.typography.titleLarge,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(horizontal = 26.dp, vertical = 12.dp)
                        )
                    }
                    Text(
                        "Personal Health Monitoring System",
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(horizontal = 26.dp)
                    )
                    HorizontalDivider(Modifier.padding(vertical = 12.dp))
                    NavigationDrawerItem(
                        label = { Text("Dashboard") }, selected = true,
                        onClick = { scope.launch { drawer.close() } },
                        modifier = Modifier.padding(horizontal = 12.dp)
                    )
                    DrawerSection("Health tracking")
                    NavigationDrawerItem(
                        label = { Text("Vital Signs") }, selected = false,
                        onClick = { go(onVitalSigns) }, modifier = Modifier.padding(horizontal = 12.dp)
                    )
                    NavigationDrawerItem(label = { Text("Medication") }, selected = false, onClick = { go(onMedication) }, modifier = Modifier.padding(horizontal = 12.dp))
                    NavigationDrawerItem(
                        label = { Text("Diet") }, selected = false,
                        onClick = { go(onDiet) }, modifier = Modifier.padding(horizontal = 12.dp)
                    )
                    DrawerSection("Records")
                    NavigationDrawerItem(
                        label = { Text("Notes") }, selected = false,
                        onClick = { go(onNotes) }, modifier = Modifier.padding(horizontal = 12.dp)
                    )
                    NavigationDrawerItem(
                        label = { Text("Search") }, selected = false,
                        onClick = { go(onSearch) }, modifier = Modifier.padding(horizontal = 12.dp)
                    )
                    NavigationDrawerItem(
                        label = { Text("Appointments") }, selected = false,
                        onClick = { go(onAppointments) }, modifier = Modifier.padding(horizontal = 12.dp)
                    )
                    NavigationDrawerItem(
                        label = { Text("Doctors") }, selected = false,
                        onClick = { go(onDoctors) }, modifier = Modifier.padding(horizontal = 12.dp)
                    )
                    DrawerSection("Care and alerts")
                    NavigationDrawerItem(
                        label = { Text("Alerts") }, selected = false,
                        onClick = { go(onAlerts) }, modifier = Modifier.padding(horizontal = 12.dp)
                    )
                    NavigationDrawerItem(label = { Text("Communication") }, selected = false, onClick = { go(onCommunication) }, modifier = Modifier.padding(horizontal = 12.dp))
                    NavigationDrawerItem(label = { Text("Emergency Contacts") }, selected = false, onClick = { go(onEmergencyContacts) }, modifier = Modifier.padding(horizontal = 12.dp))
                    DrawerSection("Data Maintenance")
                    NavigationDrawerItem(
                        label = { Text("Add Medicine Type") }, selected = false,
                        onClick = { go(onAddMedicineType) }, modifier = Modifier.padding(horizontal = 12.dp)
                    )
                    NavigationDrawerItem(
                        label = { Text("Edit Records") }, selected = false,
                        onClick = { go(onEditRecords) }, modifier = Modifier.padding(horizontal = 12.dp)
                    )
                    NavigationDrawerItem(
                        label = { Text("Export Data") }, selected = false,
                        onClick = { go(onExportData) }, modifier = Modifier.padding(horizontal = 12.dp)
                    )
                    NavigationDrawerItem(
                        label = { Text("Cloud Backup / Restore") },
                        selected = false,
                        onClick = { go(onCloudBackup) },
                        modifier = Modifier.padding(horizontal = 12.dp)
                    )
                    HorizontalDivider(Modifier.padding(vertical = 8.dp))
                    NavigationDrawerItem(
                        label = { Text("Settings") }, selected = false,
                        onClick = { go(onSettings) }, modifier = Modifier.padding(horizontal = 12.dp)
                    )
                    NavigationDrawerItem(
                        label = { Text("Logout") }, selected = false,
                        onClick = { scope.launch { drawer.close(); requestLogout() } },
                        modifier = Modifier.padding(horizontal = 12.dp)
                    )
                }
            }
        }
    ) {
        Column(
            modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(
                    onClick = { onInteraction(); scope.launch { drawer.open() } },
                    modifier = Modifier.semantics { contentDescription = "Open navigation menu" }
                ) {
                    Text(
                        "☰",
                        color = menuTint,
                        style = MaterialTheme.typography.headlineSmall,
                        modifier = Modifier.graphicsLayer { rotationZ = menuRotation }
                    )
                }
                Spacer(Modifier.width(12.dp))
                Text("Dashboard", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
            }
            AnimatedVisibility(
                visible = showContent,
                enter = fadeIn(tween(350)) + slideInVertically(tween(350), initialOffsetY = { it / 8 })
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    Card(
                        modifier = Modifier.fillMaxWidth().phmsHoverLift(),
                        shape = RoundedCornerShape(28.dp),
                        colors = CardDefaults.cardColors(containerColor = Color.Transparent),
                        elevation = CardDefaults.cardElevation(defaultElevation = 6.dp)
                    ) {
                        Column(
                            Modifier.fillMaxWidth()
                                .background(
                                    Brush.linearGradient(
                                        listOf(Color(0xFF08796F), Color(0xFF2267A0), Color(0xFF394B8A))
                                    )
                                )
                                .padding(24.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Text(
                                "YOUR HEALTH, ORGANIZED",
                                color = Color(0xFFBDF9EB),
                                style = MaterialTheme.typography.labelLarge
                            )
                            Text(
                                "Welcome to PHMS",
                                color = Color.White,
                                style = MaterialTheme.typography.headlineSmall,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                "Your care contacts and personal health records, together in one place.",
                                color = Color(0xFFF0FBFF),
                                style = MaterialTheme.typography.bodyLarge
                            )
                            OutlinedButton(
                                onClick = { onInteraction(); onDoctors() }
                            ) { Text("View my doctors", color = Color.White) }
                        }
                    }
                    Text(
                        "Quick access",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        DashboardActionCard(
                            title = "Vital Signs", detail = "Readings and limits", symbol = "♥",
                            modifier = Modifier.weight(1f), onClick = { onInteraction(); onVitalSigns() }
                        )
                        DashboardActionCard(
                            title = "Alerts", detail = "Vital and medication alerts", symbol = "!",
                            modifier = Modifier.weight(1f), onClick = { onInteraction(); onAlerts() }
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        DashboardActionCard(
                            title = "Doctors", detail = "Saved care contacts", symbol = "✚",
                            modifier = Modifier.weight(1f), onClick = { onInteraction(); onDoctors() }
                        )
                        DashboardActionCard(
                            title = "Medicine Types", detail = "Manage your catalog", symbol = "✦",
                            modifier = Modifier.weight(1f), onClick = { onInteraction(); onAddMedicineType() }
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        DashboardActionCard(
                            title = "Edit Records", detail = "Update saved details", symbol = "✎",
                            modifier = Modifier.weight(1f), onClick = { onInteraction(); onEditRecords() }
                        )
                        DashboardActionCard(
                            title = "Export Data", detail = "PDF and CSV files", symbol = "⇩",
                            modifier = Modifier.weight(1f), onClick = { onInteraction(); onExportData() }
                        )
                    }
                    Text(
                        "Other health modules will become available after team integration.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

@Composable
private fun DrawerSection(label: String) {
    Text(
        label, style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 28.dp, top = 14.dp, bottom = 6.dp)
    )
}

@Composable
private fun PendingItem(label: String) {
    // Noninteractive text: unfinished modules must not act like working navigation links.
    Text(
        text = "$label · Coming soon",
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 28.dp, vertical = 12.dp)
    )
}

@Composable
private fun DashboardActionCard(
    title: String,
    detail: String,
    symbol: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val tileColor = when (title) {
        "Doctors" -> MaterialTheme.colorScheme.primaryContainer
        "Medicine Types" -> MaterialTheme.colorScheme.secondaryContainer
        "Edit Records" -> MaterialTheme.colorScheme.tertiaryContainer
        else -> MaterialTheme.colorScheme.surface
    }
    Card(
        modifier = modifier.heightIn(min = 150.dp).phmsHoverLift(),
        onClick = onClick,
        shape = RoundedCornerShape(22.dp),
        colors = CardDefaults.cardColors(containerColor = tileColor.copy(alpha = 0.94f)),
        elevation = CardDefaults.cardElevation(defaultElevation = 3.dp)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(symbol, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.headlineMedium)
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Text(
                detail,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
