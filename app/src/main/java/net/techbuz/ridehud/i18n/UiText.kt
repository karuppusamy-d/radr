package net.techbuz.ridehud.i18n

import android.content.Context
import androidx.annotation.PluralsRes
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import net.techbuz.ridehud.ui.RideHudFormat
import net.techbuz.ridehud.core.protocol.UnitSystem

// Defers string resolution to the active locale so ViewModels and services never cache stale language text.
sealed interface UiText {
    fun resolve(context: Context): String

    @Composable
    fun asString(): String = resolve(LocalContext.current)

    data class Resource(@StringRes val id: Int, val args: List<Any> = emptyList()) : UiText {
        constructor(@StringRes id: Int, vararg args: Any) : this(id, args.toList())

        override fun resolve(context: Context): String {
            val localized = AppLocales.localizedContext(context)
            if (args.isEmpty()) return localized.getString(id)
            val resolvedArgs = args.map { if (it is UiText) it.resolve(localized) else it }.toTypedArray()
            return localized.getString(id, *resolvedArgs)
        }
    }

    data class Plural(@PluralsRes val id: Int, val quantity: Int, val args: List<Any> = emptyList()) : UiText {
        constructor(@PluralsRes id: Int, quantity: Int, vararg args: Any) : this(id, quantity, args.toList())

        override fun resolve(context: Context): String {
            val localized = AppLocales.localizedContext(context)
            if (args.isEmpty()) return localized.resources.getQuantityString(id, quantity)
            val resolvedArgs = args.map { if (it is UiText) it.resolve(localized) else it }.toTypedArray()
            return localized.resources.getQuantityString(id, quantity, *resolvedArgs)
        }
    }

    data class Distance(val meters: Int?, val units: UnitSystem) : UiText {
        override fun resolve(context: Context): String = RideHudFormat.distance(context, meters, units)
    }

    data class Literal(val value: String) : UiText {
        override fun resolve(context: Context): String = value
    }

    companion object {
        fun of(@StringRes id: Int, vararg args: Any): UiText = Resource(id, args.toList())
        fun plural(@PluralsRes id: Int, quantity: Int, vararg args: Any): UiText = Plural(id, quantity, args.toList())
        fun literal(value: String): UiText = Literal(value)
    }
}
