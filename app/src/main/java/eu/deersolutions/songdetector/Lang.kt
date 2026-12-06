package eu.deersolutions.songdetector

import android.app.Activity
import android.app.LocaleManager
import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.os.LocaleList
import java.util.Locale

/**
 * Jazyk aplikace nezávisle na jazyku telefonu.
 * Android 13+: systémová volba jazyka aplikace (platí i pro oznámení a služby, je vidět v Nastavení).
 * Starší: uloží se do nastavení a [wrap] ho použije v aktivitě i službách.
 */
object Lang {
    private const val PREFS = "detector"
    private const val KEY = "lang"
    val SUPPORTED = listOf("cs", "en")

    /** Jazyk, ve kterém se aplikace právě zobrazuje ("cs" nebo "en"). */
    fun current(ctx: Context): String =
        if (ctx.resources.configuration.locales[0].language == "cs") "cs" else "en"

    fun set(activity: Activity, tag: String) {
        if (Build.VERSION.SDK_INT >= 33) {
            // systém aktivitu sám znovu vytvoří
            activity.getSystemService(LocaleManager::class.java).applicationLocales = LocaleList.forLanguageTags(tag)
        } else {
            activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, tag).commit()
            activity.recreate()
        }
    }

    /** Pro attachBaseContext na Androidu 12 a starším. */
    fun wrap(base: Context): Context {
        if (Build.VERSION.SDK_INT >= 33) return base
        val tag = base.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null) ?: return base
        val cfg = Configuration(base.resources.configuration)
        cfg.setLocale(Locale.forLanguageTag(tag))
        return base.createConfigurationContext(cfg)
    }
}
