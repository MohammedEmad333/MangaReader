package com.mangareader.app

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/** Browses saved metadata without invoking an extension or checking untapped chapters. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SavedDownloadsChapters(
    title: String,
    chapters: List<Chapter>,
    loading: Boolean,
    error: String?,
    onOpen: (Int) -> Unit,
    onBack: () -> Unit,
) {
    BackHandler(onBack = onBack)
    Surface(modifier = Modifier.fillMaxSize()) {
        Column {
            TopAppBar(
                title = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = { BackButton(onBack) },
            )
            if (loading) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                Text(
                    "Checking saved chapter…",
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            ErrorBanner(error = error)
            LazyColumn {
                itemsIndexed(chapters, key = { _, chapter -> chapter.id }) { index, chapter ->
                    ListItem(
                        headlineContent = { Text(chapter.name) },
                        modifier = Modifier.clickable(role = Role.Button) { onOpen(index) },
                    )
                }
            }
        }
    }
}
