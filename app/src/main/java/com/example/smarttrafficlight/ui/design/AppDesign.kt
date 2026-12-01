package com.example.smarttrafficlight.ui.design

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Token desain mengikuti berkas "Desain Baru" (Smart Traffic Light Rawamangun):
 * latar #F6F6F7, teks #17191C, teks sekunder #666A72, border #E7E8EB,
 * merah utama #D52B3A, merah tua #A91F2B, kartu radius 24, tombol pil 56/52.
 */
object AppColors {
    val Background = Color(0xFFF6F6F7)
    val Surface = Color.White
    val TextPrimary = Color(0xFF17191C)
    val TextSecondary = Color(0xFF666A72)
    val Border = Color(0xFFE7E8EB)
    val Red = Color(0xFFD52B3A)
    val RedDark = Color(0xFFA91F2B)
    val RedTint = Color(0xFFFCEBED)
    val Track = Color(0xFFF0F1F3)

    val GreenBg = Color(0xFFE9F6EF)
    val GreenFg = Color(0xFF17794A)
    val AmberBg = Color(0xFFFFF5DF)
    val AmberFg = Color(0xFF8A5A00)
    val RedBg = Color(0xFFFDECEF)
    val RedFg = Color(0xFFB3202F)
    val BlueBg = Color(0xFFEAF2FA)
    val BlueFg = Color(0xFF2C6AA0)
    val NeutralBg = Color(0xFFF0F1F3)
    val NeutralFg = Color(0xFF45484F)
}

@Composable
fun DesignCard(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        color = AppColors.Surface,
        border = BorderStroke(1.dp, AppColors.Border)
    ) {
        Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            content = content
        )
    }
}

@Composable
fun PrimaryPillButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true
) {
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.fillMaxWidth().height(56.dp),
        shape = RoundedCornerShape(999.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = AppColors.Red,
            contentColor = Color.White,
            disabledContainerColor = Color(0xFFD9DADD),
            disabledContentColor = Color(0xFF8B8F96)
        )
    ) {
        Text(text, fontSize = 16.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
fun SecondaryPillButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true
) {
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.fillMaxWidth().height(52.dp),
        shape = RoundedCornerShape(999.dp),
        border = BorderStroke(1.dp, AppColors.Border),
        colors = ButtonDefaults.buttonColors(
            containerColor = Color.White,
            contentColor = AppColors.TextPrimary,
            disabledContainerColor = AppColors.Track,
            disabledContentColor = Color(0xFF8B8F96)
        )
    ) {
        Text(text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
    }
}

/** Chip status kecil (cg/cy/cr/cb/cn pada desain). */
enum class ChipTone { GREEN, AMBER, RED, BLUE, NEUTRAL }

@Composable
fun StatusChip(text: String, tone: ChipTone, modifier: Modifier = Modifier) {
    val (bg, fg) = when (tone) {
        ChipTone.GREEN -> AppColors.GreenBg to AppColors.GreenFg
        ChipTone.AMBER -> AppColors.AmberBg to AppColors.AmberFg
        ChipTone.RED -> AppColors.RedBg to AppColors.RedFg
        ChipTone.BLUE -> AppColors.BlueBg to AppColors.BlueFg
        ChipTone.NEUTRAL -> AppColors.NeutralBg to AppColors.NeutralFg
    }
    Box(
        modifier = modifier
            .height(28.dp)
            .clip(RoundedCornerShape(999.dp))
            .background(bg)
            .padding(horizontal = 12.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(text, color = fg, fontSize = 12.sp, fontWeight = FontWeight.Bold)
    }
}

/** Segmented control berbentuk pil (kelas .sg pada desain). */
@Composable
fun <T> PillSegmented(
    options: List<Pair<T, String>>,
    selected: T,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(999.dp))
            .background(AppColors.Track)
            .padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        options.forEach { (value, label) ->
            val on = value == selected
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(40.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .background(if (on) AppColors.Red else Color.Transparent)
                    .clickable { onSelect(value) },
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = label,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = if (on) Color.White else AppColors.NeutralFg
                )
            }
        }
    }
}

/** Baris label–nilai untuk kartu data. */
@Composable
fun InfoRow(label: String, value: String, emphasize: Boolean = false) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, color = AppColors.TextSecondary, fontSize = 13.sp, fontWeight = FontWeight.Medium)
        Text(
            value,
            color = if (emphasize) AppColors.RedDark else AppColors.TextPrimary,
            fontSize = 14.sp,
            fontWeight = FontWeight.Bold
        )
    }
}

@Composable
fun CircleDot(color: Color, size: Int = 8) {
    Box(Modifier.size(size.dp).clip(CircleShape).background(color))
}
