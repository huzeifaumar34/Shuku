package app.shuku

import android.content.Context
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance

/** mode: 0 = sistema, 1 = claro, 2 = escuro, 3 = preto (AMOLED). accent: ARGB. */
data class ThemeConfig(val mode: Int = 0, val accent: Long = 0xFF1E88E5)

object ThemeStore {
    val accents: List<Pair<String, Long>> = listOf(
        "Roxo" to 0xFF6650A4,
        "Azul" to 0xFF1E88E5,
        "Turquesa" to 0xFF00897B,
        "Verde" to 0xFF2E7D32,
        "Dourado" to 0xFFF9A825,
        "Laranja" to 0xFFEF6C00,
        "Vermelho" to 0xFFD32F2F,
        "Rosa" to 0xFFD81B60,
    )

    private const val FILE = "shuku_theme"

    fun load(ctx: Context): ThemeConfig {
        val p = ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        return ThemeConfig(p.getInt("mode", 0), p.getLong("accent", 0xFF1E88E5))
    }

    fun save(ctx: Context, c: ThemeConfig) {
        ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit()
            .putInt("mode", c.mode).putLong("accent", c.accent).apply()
    }

    fun scheme(c: ThemeConfig, systemDark: Boolean): ColorScheme {
        val dark = when (c.mode) { 1 -> false; 2, 3 -> true; else -> systemDark }
        val accent = Color(c.accent)
        val surface = when {
            !dark -> Color(0xFFFFFBFE)
            c.mode == 3 -> Color.Black
            else -> Color(0xFF121212)
        }
        val base = if (dark) darkColorScheme() else lightColorScheme()
        return base.copy(
            primary = accent,
            onPrimary = if (accent.luminance() > 0.5f) Color.Black else Color.White,
            primaryContainer = lerp(surface, accent, 0.30f),
            onPrimaryContainer = if (dark) Color.White else Color.Black,
            background = surface,
            surface = surface,
        )
    }
}
