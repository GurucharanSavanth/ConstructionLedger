package com.constructioncost.nativeapp.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.unit.dp

/** The confirmation after saving: a dark pill with a check beside the words. The host announces it. */
@Composable
internal fun SavedSnackbarHost(state: SnackbarHostState) {
    SnackbarHost(state) { data ->
        Surface(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), shape = RoundedCornerShape(36.dp),
            color = WebColors.ink, contentColor = Color.White) {
            Row(Modifier.heightIn(min = 64.dp).padding(horizontal = 26.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                Canvas(Modifier.size(20.dp)) {
                    val line = 2.5.dp.toPx()
                    val turn = Offset(size.width * .38f, size.height * .76f)
                    drawLine(Color.White, Offset(size.width * .08f, size.height * .48f), turn, line, StrokeCap.Round)
                    drawLine(Color.White, turn, Offset(size.width * .92f, size.height * .24f), line, StrokeCap.Round)
                }
                Text(data.visuals.message, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            }
        }
    }
}
