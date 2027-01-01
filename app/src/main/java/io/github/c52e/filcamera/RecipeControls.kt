package io.github.c52e.filcamera

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.c52e.filcamera.strings.R as Texts
import io.github.c52e.filcamera.strings.tr

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
internal fun StockOptions(value: String, groups: List<StockGroup>, change: (String) -> Unit) {
    val current = remember { BringIntoViewRequester() }
    LaunchedEffect(Unit) { current.bringIntoView() }
    groups.forEach { group ->
        Text(
            tr(group.title),
            Modifier.padding(start = 16.dp, top = 12.dp, bottom = 4.dp).semantics { heading() },
            fontSize = 12.sp,
            color = Muted,
        )
        group.choices.forEach { (id, option) ->
            val chosen = id == value
            Row(
                Modifier.fillMaxWidth()
                    .then(if (chosen) Modifier.bringIntoViewRequester(current) else Modifier)
                    .selectable(chosen, onClick = { change(id) }, role = Role.RadioButton)
                    .heightIn(min = 56.dp)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RadioButton(selected = chosen, onClick = null)
                Text(
                    option.name,
                    Modifier.padding(start = 8.dp).weight(1f),
                    fontSize = 14.sp,
                    color = if (chosen) Accent else MaterialTheme.colorScheme.onSurface,
                )
            }
        }
    }
}

@Composable
internal fun RecipeTabs(group: Int, select: (Int) -> Unit) {
    Row(Modifier.fillMaxWidth()) {
        listOf(tr(Texts.string.film), tr(Texts.string.print), tr(Texts.string.effects))
            .forEachIndexed { index, label ->
                TextButton(
                    onClick = { select(index) },
                    contentPadding = PaddingValues(horizontal = 2.dp),
                    modifier =
                        Modifier.weight(1f).heightIn(min = 48.dp).semantics {
                            selected = group == index
                        },
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            label,
                            maxLines = 1,
                            color = if (group == index) MaterialTheme.colorScheme.primary else Muted,
                        )
                        if (group == index)
                            HorizontalDivider(
                                Modifier.width(24.dp),
                                thickness = 2.dp,
                                color = MaterialTheme.colorScheme.primary,
                            )
                    }
                }
            }
    }
}
