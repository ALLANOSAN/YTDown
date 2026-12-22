package com.example.ytdown.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.example.ytdown.R

val Poppins = FontFamily(
    Font(R.font.poppins_regular, FontWeight.Normal),
    Font(R.font.poppins_medium, FontWeight.Medium),
    Font(R.font.poppins_semibold, FontWeight.SemiBold),
    Font(R.font.poppins_bold, FontWeight.Bold),
)

private fun poppins(weight: FontWeight, size: Int) = TextStyle(fontFamily = Poppins, fontWeight = weight, fontSize = size.sp)

val Typography = Typography(
    displayLarge = poppins(FontWeight.Bold, 32),
    headlineMedium = poppins(FontWeight.SemiBold, 24),
    titleLarge = poppins(FontWeight.SemiBold, 20),
    bodyLarge = poppins(FontWeight.Normal, 16),
    labelMedium = poppins(FontWeight.Medium, 14).copy(letterSpacing = 0.5.sp),
)
