package com.constructioncost.nativeapp.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp

/** The filter control at the head of a chip strip; the count says how many filters are on. */
@Composable
internal fun FilterButton(active: Int, open: () -> Unit) {
    BadgedBox({ if (active > 0) Badge(containerColor = WebColors.alertInk, contentColor = Color.White) { Text("$active") } }) {
        Surface(onClick = open, modifier = Modifier.size(48.dp).semantics {
            role = Role.Button
            contentDescription = if (active == 0) "Filters" else "Filters, $active active"
        },
            shape = CircleShape, color = if (active == 0) Color.White else WebColors.mint) {
            Box(contentAlignment = Alignment.Center) { WebIcon("filter") }
        }
    }
}

/** Items run from the top; while they do not fill the list, the last one (its actions) sits at the foot of the screen. */
internal object FootLast : Arrangement.Vertical {
    override fun Density.arrange(totalSize: Int, sizes: IntArray, outPositions: IntArray) {
        var y = 0
        sizes.forEachIndexed { index, size -> outPositions[index] = y; y += size }
        if (sizes.isNotEmpty() && y < totalSize) outPositions[sizes.lastIndex] = totalSize - sizes.last()
    }
}
