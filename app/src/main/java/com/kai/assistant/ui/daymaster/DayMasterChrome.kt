package com.kai.assistant.ui.daymaster

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Dark navy shell used by the Day Master screens inside Business. */
object DayMasterColors {
    val Navy = Color(0xFF071433)
    val NavyDeep = Color(0xFF040C20)
    val Card = Color(0xFF122348)
    val Line = Color(0xFF2A4068)
    val Ink = Color(0xFFF4F7FF)
    val Muted = Color(0xFF9AABC8)
    val Accent = Color(0xFF7EB6FF)
    val Gold = Color(0xFFE4B15A)
    val Teal = Color(0xFF2DD4BF)
    val Purple = Color(0xFF8B5CF6)
}

@Composable
fun DayMasterButton(label: String, color: Color, onClick: () -> Unit, ink: Color = DayMasterColors.NavyDeep) {
    Button(
        onClick = onClick,
        shape = RoundedCornerShape(14.dp),
        colors = ButtonDefaults.buttonColors(containerColor = color, contentColor = ink),
    ) {
        Text(label, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
fun DayMasterCard(content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(DayMasterColors.Card)
            .border(1.dp, DayMasterColors.Line, RoundedCornerShape(20.dp))
            .padding(16.dp),
        content = content,
    )
}

@Composable
fun DayMasterField(value: String, onChange: (String) -> Unit, label: String) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(label) },
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        colors = OutlinedTextFieldDefaults.colors(
            focusedTextColor = DayMasterColors.Ink,
            unfocusedTextColor = DayMasterColors.Ink,
            focusedBorderColor = DayMasterColors.Accent,
            unfocusedBorderColor = DayMasterColors.Line,
            focusedLabelColor = DayMasterColors.Accent,
            unfocusedLabelColor = DayMasterColors.Muted,
            cursorColor = DayMasterColors.Accent,
            focusedContainerColor = DayMasterColors.NavyDeep,
            unfocusedContainerColor = DayMasterColors.NavyDeep,
        ),
    )
}

@Composable
fun DayMasterChip(selected: Boolean, label: String, onClick: () -> Unit) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = { Text(label, fontSize = 13.sp, fontWeight = FontWeight.Medium) },
        colors = FilterChipDefaults.filterChipColors(
            containerColor = DayMasterColors.NavyDeep,
            labelColor = DayMasterColors.Ink,
            selectedContainerColor = DayMasterColors.Accent,
            selectedLabelColor = DayMasterColors.NavyDeep,
        ),
        border = FilterChipDefaults.filterChipBorder(
            enabled = true,
            selected = selected,
            borderColor = DayMasterColors.Line,
            selectedBorderColor = DayMasterColors.Accent,
        ),
    )
}
