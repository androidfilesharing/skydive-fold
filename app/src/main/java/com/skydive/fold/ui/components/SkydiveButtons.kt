package com.skydive.fold.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonColors
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

val SkydiveButtonShape = RoundedCornerShape(12.dp)
val SkydiveButtonPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp)
val SkydiveButtonMinHeight = 44.dp

@Composable
fun SkydiveButtonLabel(
    text: String,
    modifier: Modifier = Modifier,
    fontSize: TextUnit = 13.sp,
    fontWeight: FontWeight = FontWeight.Medium,
    color: Color = Color.Unspecified
) {
    Text(
        text = text,
        modifier = modifier,
        fontSize = fontSize,
        fontWeight = fontWeight,
        color = color,
        textAlign = TextAlign.Center,
        maxLines = 1,
        softWrap = false,
        overflow = TextOverflow.Ellipsis
    )
}

@Composable
fun SkydiveEqualButtonRow(
    modifier: Modifier = Modifier,
    content: @Composable RowScope.() -> Unit
) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min),
        content = content
    )
}

@Composable
fun SkydiveOutlinedButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    content: @Composable RowScope.() -> Unit
) {
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        shape = SkydiveButtonShape,
        contentPadding = SkydiveButtonPadding,
        modifier = modifier.heightIn(min = SkydiveButtonMinHeight),
        content = content
    )
}

@Composable
fun SkydiveOutlinedButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    fontSize: TextUnit = 13.sp
) {
    SkydiveOutlinedButton(
        onClick = onClick,
        modifier = modifier,
        enabled = enabled
    ) {
        SkydiveButtonLabel(text = label, fontSize = fontSize)
    }
}

@Composable
fun SkydiveFilledButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    colors: ButtonColors = ButtonDefaults.buttonColors(),
    content: @Composable RowScope.() -> Unit
) {
    Button(
        onClick = onClick,
        enabled = enabled,
        shape = SkydiveButtonShape,
        colors = colors,
        contentPadding = SkydiveButtonPadding,
        modifier = modifier.heightIn(min = SkydiveButtonMinHeight),
        content = content
    )
}

@Composable
fun SkydiveTonalButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    fontSize: TextUnit = 13.sp
) {
    FilledTonalButton(
        onClick = onClick,
        enabled = enabled,
        shape = SkydiveButtonShape,
        contentPadding = SkydiveButtonPadding,
        modifier = modifier.heightIn(min = SkydiveButtonMinHeight)
    ) {
        SkydiveButtonLabel(text = label, fontSize = fontSize, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
fun SkydiveTextButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    content: @Composable RowScope.() -> Unit
) {
    TextButton(
        onClick = onClick,
        enabled = enabled,
        shape = SkydiveButtonShape,
        contentPadding = SkydiveButtonPadding,
        modifier = modifier.heightIn(min = SkydiveButtonMinHeight),
        content = content
    )
}

@Composable
fun SkydiveTextButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    fontSize: TextUnit = 13.sp,
    color: Color = Color.Unspecified
) {
    SkydiveTextButton(
        onClick = onClick,
        modifier = modifier,
        enabled = enabled
    ) {
        SkydiveButtonLabel(text = label, fontSize = fontSize, color = color)
    }
}
