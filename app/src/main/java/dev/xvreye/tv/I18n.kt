package dev.xvreye.tv

import android.content.Context
import androidx.annotation.StringRes

/** Looks up a translated string anywhere (also outside composables and in the network layer). Set once from MainActivity. */
object Tr { lateinit var app: Context }

fun t(@StringRes id: Int, vararg args: Any): String = Tr.app.getString(id, *args)

/** Languages offered in the app. [tag] "" = follow the phone. */
class Lang(val tag: String, val flag: String, val name: String)

object Langs {
    val all = listOf(
        Lang("en", "🇬🇧", "English"), Lang("es", "🇪🇸", "Español"), Lang("es-419", "🌎", "Español (Latinoamérica)"), Lang("pt", "🇵🇹", "Português"),
        Lang("fr", "🇫🇷", "Français"), Lang("de", "🇩🇪", "Deutsch"), Lang("it", "🇮🇹", "Italiano"), Lang("zh", "🇨🇳", "中文"), Lang("ja", "🇯🇵", "日本語"),
        Lang("pl", "🇵🇱", "Polski"), Lang("uk", "🇺🇦", "Українська"), Lang("bg", "🇧🇬", "Български"), Lang("ro", "🇷🇴", "Română"),
        Lang("fi", "🇫🇮", "Suomi"), Lang("sv", "🇸🇪", "Svenska"), Lang("nb", "🇳🇴", "Norsk"),
    )

    /** [ctx] with the chosen language applied (unchanged when the user follows the phone). */
    fun wrap(ctx: Context): Context {
        val tag = Prefs.lang(ctx)
        if (tag.isEmpty()) return ctx
        val loc = java.util.Locale.forLanguageTag(tag)
        java.util.Locale.setDefault(loc)
        val cfg = android.content.res.Configuration(ctx.resources.configuration)
        cfg.setLocales(android.os.LocaleList(loc))
        return ctx.createConfigurationContext(cfg)
    }
}
