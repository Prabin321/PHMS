package com.phms.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.AddCircle
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Phone
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.ShoppingCart
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

/**
 * A consistent, accessible PHMS screen title. Uses only core Material icons,
 * without a large icon-pack dependency. Icons are decorative; screen readers
 * announce the title once as a heading.
 */
@Composable
internal fun PhmsPageHeading(title: String, compact: Boolean = false) {
    val image: ImageVector = when (title) {
        "Dashboard" -> Icons.Default.Home
        "Vital Signs", "Health tracking" -> Icons.Default.Favorite
        "Medication", "Add Medicine Type" -> Icons.Default.AddCircle
        "Diet" -> Icons.Default.ShoppingCart
        "Notes" -> Icons.Default.List
        "Search" -> Icons.Default.Search
        "Appointments" -> Icons.Default.DateRange
        "Doctors" -> Icons.Default.Person
        "Alerts" -> Icons.Default.Notifications
        "Communication" -> Icons.Default.Email
        "Emergency Contacts" -> Icons.Default.Phone
        "Edit Record", "Edit Records" -> Icons.Default.Edit
        "Export Data" -> Icons.Default.Share
        "Encrypted Cloud Backup" -> Icons.Default.Lock
        "Settings" -> Icons.Default.Settings
        "Delete Account" -> Icons.Default.Delete
        "Login", "Reset password" -> Icons.Default.Lock
        "Create your PHMS account" -> Icons.Default.AccountCircle
        else -> Icons.Default.Info
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Icon(
            imageVector = image,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(if (compact) 22.dp else 26.dp)
        )
        Text(
            text = title,
            modifier = Modifier.semantics { heading() },
            style = if (compact) MaterialTheme.typography.titleLarge
                    else MaterialTheme.typography.headlineMedium,
            color = MaterialTheme.colorScheme.onSurface
        )
    }
}
