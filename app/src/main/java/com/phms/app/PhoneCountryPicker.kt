package com.phms.app

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.google.i18n.phonenumbers.PhoneNumberUtil
import java.text.Collator
import java.util.Locale

internal data class PhoneCountry(val region: String, val name: String, val dialingCode: String) {
    val flag: String = region.map { String(Character.toChars(0x1F1E6 + (it - 'A'))) }.joinToString("")
}

internal fun loadPhoneCountries(locale: Locale): List<PhoneCountry> {
    val phoneNumbers = PhoneNumberUtil.getInstance()
    val collator = Collator.getInstance(locale)
    return phoneNumbers.supportedRegions.map { region ->
        PhoneCountry(
            region = region,
            name = Locale.Builder().setRegion(region).build().getDisplayCountry(locale),
            dialingCode = "+${phoneNumbers.getCountryCodeForRegion(region)}"
        )
    }.sortedWith(compareBy(collator) { it.name })
}

internal fun filterPhoneCountries(countries: List<PhoneCountry>, query: String): List<PhoneCountry> {
    val search = query.trim()
    return if (search.startsWith('+') || search.firstOrNull()?.isDigit() == true) {
        val digits = search.removePrefix("+").trim()
        countries.filter { it.dialingCode.drop(1).startsWith(digits) }
    } else {
        countries.filter { it.name.contains(search, ignoreCase = true) }
    }
}

@Composable
internal fun PhoneCountryPicker(
    selected: PhoneCountry,
    countries: List<PhoneCountry>,
    onSelect: (PhoneCountry) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true
) {
    var open by rememberSaveable { mutableStateOf(false) }
    OutlinedButton(
        onClick = { open = true },
        enabled = enabled,
        modifier = modifier.defaultMinSize(minHeight = 56.dp).requiredField(),
        shape = MaterialTheme.shapes.medium,
        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp)
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text("Country or region *", style = MaterialTheme.typography.labelSmall, textAlign = TextAlign.Center)
            Text("${selected.flag} ${selected.dialingCode}", textAlign = TextAlign.Center)
            Text(
                selected.name,
                style = MaterialTheme.typography.bodySmall,
                textAlign = TextAlign.Center
            )
        }
    }

    if (open) {
        Dialog(onDismissRequest = { open = false }) {
            var query by rememberSaveable { mutableStateOf("") }
            val matches = remember(countries, query) { filterPhoneCountries(countries, query) }
            Surface(shape = MaterialTheme.shapes.extraLarge) {
                Column(
                    modifier = Modifier.fillMaxWidth().fillMaxHeight(0.8f).padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        "Choose country or region",
                        modifier = Modifier.semantics { heading() },
                        style = MaterialTheme.typography.titleLarge
                    )
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("Search name or dialing code") },
                        singleLine = true
                    )
                    LazyColumn(modifier = Modifier.weight(1f)) {
                        if (matches.isEmpty()) {
                            item { Text("No countries or regions found", modifier = Modifier.padding(12.dp)) }
                        }
                        items(matches, key = { it.region }) { country ->
                            ListItem(
                                modifier = Modifier.clickable(role = Role.Button) {
                                    onSelect(country)
                                    open = false
                                },
                                headlineContent = { Text(country.name) },
                                leadingContent = { Text(country.flag) },
                                trailingContent = { Text(country.dialingCode) }
                            )
                        }
                    }
                    TextButton(onClick = { open = false }, modifier = Modifier.align(Alignment.End)) {
                        Text("Cancel")
                    }
                }
            }
        }
    }
}
