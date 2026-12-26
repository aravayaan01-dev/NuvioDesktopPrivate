package com.nuvio.app.features.streams

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DesktopStreamFilterBar(
    filter: DesktopStreamFilterState,
    onFilterChange: (DesktopStreamFilterState) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        OutlinedTextField(
            value = filter.searchQuery,
            onValueChange = { onFilterChange(filter.copy(searchQuery = it)) },
            placeholder = { Text("Search streams (quality, release, language, addon...)") },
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
            modifier = Modifier.fillMaxWidth(),
        )

        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            listOf("4K", "1080p", "720p").forEach { res ->
                FilterChip(
                    selected = filter.resolution == res,
                    onClick = {
                        onFilterChange(filter.copy(resolution = if (filter.resolution == res) null else res))
                    },
                    label = { Text(res, style = MaterialTheme.typography.labelSmall) },
                )
            }
            FilterChip(
                selected = filter.dvOnly,
                onClick = { onFilterChange(filter.copy(dvOnly = !filter.dvOnly)) },
                label = { Text("DV", style = MaterialTheme.typography.labelSmall) },
            )
            FilterChip(
                selected = filter.hdrOnly,
                onClick = { onFilterChange(filter.copy(hdrOnly = !filter.hdrOnly)) },
                label = { Text("HDR", style = MaterialTheme.typography.labelSmall) },
            )
            FilterChip(
                selected = filter.hevcOnly,
                onClick = { onFilterChange(filter.copy(hevcOnly = !filter.hevcOnly)) },
                label = { Text("HEVC", style = MaterialTheme.typography.labelSmall) },
            )
            FilterChip(
                selected = filter.atmosOnly,
                onClick = { onFilterChange(filter.copy(atmosOnly = !filter.atmosOnly)) },
                label = { Text("Atmos", style = MaterialTheme.typography.labelSmall) },
            )
            FilterChip(
                selected = filter.cachedOnly,
                onClick = { onFilterChange(filter.copy(cachedOnly = !filter.cachedOnly)) },
                label = { Text("Cached", style = MaterialTheme.typography.labelSmall) },
            )
            FilterChip(
                selected = filter.sort != DesktopStreamSort.DEFAULT,
                onClick = {
                    val values = DesktopStreamSort.entries
                    val next = values[(values.indexOf(filter.sort) + 1) % values.size]
                    onFilterChange(filter.copy(sort = next))
                },
                label = { Text("Sort: ${filter.sort.label}", style = MaterialTheme.typography.labelSmall) },
            )
            if (filter.activeCount > 0) {
                FilterChip(
                    selected = false,
                    onClick = { onFilterChange(DesktopStreamFilterState()) },
                    label = { Text("Reset", style = MaterialTheme.typography.labelSmall) },
                )
            }
        }
    }
}
