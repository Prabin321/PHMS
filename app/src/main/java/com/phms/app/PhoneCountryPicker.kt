package com.phms.app

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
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
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.VisualTransformation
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

internal fun defaultPhoneRegion(countries: List<PhoneCountry>, locale: Locale): String =
    countries.firstOrNull { it.region == locale.country }?.region ?: "US"

@Composable
internal fun InternationalPhoneField(
    label: String,
    selected: PhoneCountry,
    countries: List<PhoneCountry>,
    onSelect: (PhoneCountry) -> Unit,
    value: String,
    onValueChange: (String) -> Unit,
    target: FormFieldTarget,
    required: Boolean,
    enabled: Boolean,
    error: String?
) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val countryPicker: @Composable (Modifier) -> Unit = { modifier ->
            PhoneCountryPicker(selected, countries, onSelect, modifier, enabled, required)
        }
        val phoneField: @Composable (Modifier) -> Unit = { modifier ->
            var focused by remember { mutableStateOf(false) }
            // Keep the editor's original text, selection, and IME composition while it is focused.
            val transformation = remember(focused, value, selected.region) {
                if (focused) VisualTransformation.None
                else nationalPhoneNumber(value, selected.region)
                    ?.let(::NationalPhoneDisplay) ?: VisualTransformation.None
            }
            val fieldModifier = modifier.fillMaxWidth()
                .then(target.modifier())
                .onFocusChanged { focused = it.isFocused }
            OutlinedTextField(
                value = value,
                onValueChange = onValueChange,
                label = { Text(if (required) "$label *" else label) },
                modifier = if (required) fieldModifier.requiredField() else fieldModifier,
                enabled = enabled,
                singleLine = true,
                shape = MaterialTheme.shapes.medium,
                isError = error != null,
                supportingText = if (error != null) ({ Text(error) }) else null,
                visualTransformation = transformation,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone, imeAction = ImeAction.Next)
            )
        }
        if (maxWidth >= 300.dp && LocalDensity.current.fontScale < 1.4f) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                countryPicker(Modifier.weight(0.44f).padding(top = 8.dp))
                phoneField(Modifier.weight(0.56f))
            }
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                countryPicker(Modifier.fillMaxWidth())
                phoneField(Modifier.fillMaxWidth())
            }
        }
    }
}

@Composable
private fun PhoneCountryPicker(
    selected: PhoneCountry,
    countries: List<PhoneCountry>,
    onSelect: (PhoneCountry) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean,
    required: Boolean
) {
    var open by rememberSaveable { mutableStateOf(false) }
    val buttonModifier = modifier.defaultMinSize(minHeight = 56.dp)
    OutlinedButton(
        onClick = { open = true },
        enabled = enabled,
        modifier = if (required) buttonModifier.requiredField() else buttonModifier,
        shape = MaterialTheme.shapes.medium,
        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp)
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                if (required) "Country or region *" else "Country or region",
                style = MaterialTheme.typography.labelSmall,
                textAlign = TextAlign.Center
            )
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
