package com.mangareader.app

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat

internal val LocalSettingsSearchTarget = staticCompositionLocalOf<SettingsSearchTarget?> { null }

/** Match only the chosen row, without wrapping normal settings or invoking its action. */
@Composable
@OptIn(ExperimentalFoundationApi::class)
internal fun SettingsSearchAnchor(target: SettingsSearchTarget, content: @Composable () -> Unit) {
    if (LocalSettingsSearchTarget.current != target) {
        content()
        return
    }
    val requester = remember { BringIntoViewRequester() }
    var placed by remember { mutableStateOf(false) }
    val keyboardVisible = WindowInsets.ime.getBottom(LocalDensity.current) > 0
    // The destination may first be laid out with the keyboard still closing.
    LaunchedEffect(requester, placed, keyboardVisible) {
        if (placed) requester.bringIntoView()
    }
    Column(
        modifier = Modifier.fillMaxWidth()
            .testTag("settings-search-target-${target.name}")
            .bringIntoViewRequester(requester)
            .onGloballyPositioned { placed = true }
            .padding(horizontal = 4.dp, vertical = 2.dp)
            .border(2.dp, MaterialTheme.colorScheme.primary, MaterialTheme.shapes.medium),
    ) {
        Text(
            "Search result",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(start = 16.dp, top = 5.dp),
        )
        content()
    }
}

@Composable
internal fun SettingsSearchField(query: String, onQueryChange: (String) -> Unit) {
    val dismissKeyboard = settingsKeyboardDismissal()
    OutlinedTextField(
        value = query,
        onValueChange = onQueryChange,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        singleLine = true,
        label = { Text("Search settings") },
        leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
        trailingIcon = if (query.isNotEmpty()) {
            { IconButton(onClick = { onQueryChange("") }) { Icon(Icons.Default.Close, "Clear settings search") } }
        } else null,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { dismissKeyboard() }),
    )
}

@Composable
internal fun SettingsSearchResults(query: String, onSelect: (SettingsSearchTarget) -> Unit) {
    val results = remember(query) { searchSettings(query) }
    val dismissKeyboard = settingsKeyboardDismissal()
    SettingsColumn {
        if (results.isEmpty()) {
            Text(
                "No settings found",
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp),
            )
            PrefNote("Try a shorter word or a different spelling.")
        }
        results.forEach { item ->
            Surface(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
                shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.surfaceContainerLow,
            ) {
                ListItem(
                    headlineContent = { Text(item.label, style = MaterialTheme.typography.titleSmall) },
                    supportingContent = { Text(item.section.title) },
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    modifier = Modifier.testTag("settings-search-result-${item.name}")
                        .clickable(role = Role.Button) {
                            dismissKeyboard()
                            onSelect(item)
                        },
                )
            }
        }
    }
}

@Composable
private fun settingsKeyboardDismissal(): () -> Unit {
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val view = LocalView.current
    return {
        // Clear focus and hide both the Compose input connection and the Android IME.
        // Removing the search field alone left the keyboard overlay open on API 30.
        focus.clearFocus(force = true)
        keyboard?.hide()
        ViewCompat.getWindowInsetsController(view)?.hide(WindowInsetsCompat.Type.ime())
    }
}
