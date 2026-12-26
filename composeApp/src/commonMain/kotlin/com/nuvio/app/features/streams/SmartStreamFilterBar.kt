package com.nuvio.app.features.streams

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.FilterList
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Sort
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DesktopStreamFilterBar(
    filter: DesktopStreamFilterState,
    onFilterChange: (DesktopStreamFilterState) -> Unit,
    modifier: Modifier = Modifier,
) {
    var showFiltersDialog by remember { mutableStateOf(false) }
    var showSortMenu by remember { mutableStateOf(false) }

    val filterOnlyCount = (if (filter.resolution != null) 1 else 0) +
        (if (filter.dvOnly) 1 else 0) +
        (if (filter.hdrOnly) 1 else 0) +
        (if (filter.hevcOnly) 1 else 0) +
        (if (filter.atmosOnly) 1 else 0) +
        (if (filter.cachedOnly) 1 else 0)

    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        OutlinedTextField(
            value = filter.searchQuery,
            onValueChange = { onFilterChange(filter.copy(searchQuery = it)) },
            placeholder = { Text("Search streams...") },
            leadingIcon = {
                Icon(
                    imageVector = Icons.Rounded.Search,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
            },
            trailingIcon = {
                if (filter.searchQuery.isNotEmpty()) {
                    IconButton(onClick = { onFilterChange(filter.copy(searchQuery = "")) }) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "Clear search",
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
            },
            singleLine = true,
            shape = RoundedCornerShape(12.dp),
            textStyle = MaterialTheme.typography.bodySmall,
            modifier = Modifier.weight(1f),
        )

        FilterChip(
            selected = filterOnlyCount > 0,
            onClick = { showFiltersDialog = true },
            leadingIcon = {
                Icon(
                    imageVector = Icons.Rounded.FilterList,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                )
            },
            label = {
                Text(
                    text = if (filterOnlyCount > 0) "Filters ($filterOnlyCount)" else "Filters",
                    style = MaterialTheme.typography.labelMedium,
                )
            },
        )

        Box {
            FilterChip(
                selected = filter.sort != DesktopStreamSort.DEFAULT,
                onClick = { showSortMenu = true },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Rounded.Sort,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                },
                label = {
                    Text(
                        text = if (filter.sort == DesktopStreamSort.DEFAULT) "Sort" else filter.sort.label,
                        style = MaterialTheme.typography.labelMedium,
                    )
                },
            )
            DropdownMenu(
                expanded = showSortMenu,
                onDismissRequest = { showSortMenu = false },
            ) {
                DesktopStreamSort.entries.forEach { option ->
                    DropdownMenuItem(
                        text = {
                            Text(
                                text = if (option == filter.sort) "✓ ${option.label}" else option.label,
                            )
                        },
                        onClick = {
                            onFilterChange(filter.copy(sort = option))
                            showSortMenu = false
                        },
                    )
                }
            }
        }
    }

    if (showFiltersDialog) {
        AlertDialog(
            onDismissRequest = { showFiltersDialog = false },
            title = { Text("Filter streams") },
            text = {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text("Resolution", style = MaterialTheme.typography.labelMedium)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf("4K", "1080p", "720p").forEach { res ->
                            FilterChip(
                                selected = filter.resolution == res,
                                onClick = {
                                    onFilterChange(filter.copy(resolution = if (filter.resolution == res) null else res))
                                },
                                label = { Text(res) },
                            )
                        }
                    }

                    Text("Video & Audio", style = MaterialTheme.typography.labelMedium)
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        FilterChip(
                            selected = filter.dvOnly,
                            onClick = { onFilterChange(filter.copy(dvOnly = !filter.dvOnly)) },
                            label = { Text("Dolby Vision") },
                        )
                        FilterChip(
                            selected = filter.hdrOnly,
                            onClick = { onFilterChange(filter.copy(hdrOnly = !filter.hdrOnly)) },
                            label = { Text("HDR") },
                        )
                        FilterChip(
                            selected = filter.hevcOnly,
                            onClick = { onFilterChange(filter.copy(hevcOnly = !filter.hevcOnly)) },
                            label = { Text("HEVC") },
                        )
                        FilterChip(
                            selected = filter.atmosOnly,
                            onClick = { onFilterChange(filter.copy(atmosOnly = !filter.atmosOnly)) },
                            label = { Text("Atmos") },
                        )
                        FilterChip(
                            selected = filter.cachedOnly,
                            onClick = { onFilterChange(filter.copy(cachedOnly = !filter.cachedOnly)) },
                            label = { Text("Cached only") },
                        )
                    }
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        onFilterChange(
                            filter.copy(
                                resolution = null,
                                dvOnly = false,
                                hdrOnly = false,
                                hevcOnly = false,
                                atmosOnly = false,
                                cachedOnly = false,
                            ),
                        )
                    },
                ) {
                    Text("Reset")
                }
            },
            confirmButton = {
                TextButton(onClick = { showFiltersDialog = false }) {
                    Text("Done")
                }
            },
        )
    }
}
