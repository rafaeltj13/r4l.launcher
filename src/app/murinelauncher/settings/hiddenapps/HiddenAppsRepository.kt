package app.murinelauncher.settings.hiddenapps

import android.content.ComponentName
import android.content.Context
import android.content.SharedPreferences
import com.android.launcher3.LauncherFiles
import java.util.Collections

/**
 * Manages the set of hidden apps, persisted in SharedPreferences.
 */
object HiddenAppsRepository {
    private const val KEY_HIDDEN_APPS = "hidden_app_components"
    private const val KEY_SEARCH_HIDDEN_APPS = "search_within_hidden_apps"

    @Volatile
    private var cachedHidden: Set<String>? = null
    @Volatile
    private var cachedSearchHidden: Boolean? = null
    @Volatile
    private var registeredPrefs: SharedPreferences? = null
    private var prefListener: SharedPreferences.OnSharedPreferenceChangeListener? = null

    private fun prefs(context: Context): SharedPreferences {
        val appContext = context.applicationContext ?: context
        val sp = appContext.getSharedPreferences(LauncherFiles.SHARED_PREFERENCES_KEY, Context.MODE_PRIVATE)
        if (registeredPrefs !== sp) {
            synchronized(this) {
                if (registeredPrefs !== sp) {
                    prefListener?.let { registeredPrefs?.unregisterOnSharedPreferenceChangeListener(it) }
                    cachedHidden = null
                    cachedSearchHidden = null
                    val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
                        when (key) {
                            KEY_HIDDEN_APPS -> cachedHidden = null
                            KEY_SEARCH_HIDDEN_APPS -> cachedSearchHidden = null
                            null -> {
                                cachedHidden = null
                                cachedSearchHidden = null
                            }
                        }
                    }
                    prefListener = listener
                    sp.registerOnSharedPreferenceChangeListener(listener)
                    registeredPrefs = sp
                }
            }
        }
        return sp
    }

    /**
     * When enabled, hidden apps stay searchable in the app drawer (but still off the grid).
     */
    @JvmStatic
    fun isSearchHiddenAppsEnabled(context: Context): Boolean {
        val sp = prefs(context)
        return cachedSearchHidden ?: sp.getBoolean(KEY_SEARCH_HIDDEN_APPS, false).also {
            cachedSearchHidden = it
        }
    }

    @JvmStatic
    fun setSearchHiddenAppsEnabled(context: Context, enabled: Boolean) {
        val sp = prefs(context)
        cachedSearchHidden = enabled
        sp.edit().putBoolean(KEY_SEARCH_HIDDEN_APPS, enabled).apply()
    }

    @JvmStatic
    fun getHiddenComponents(context: Context): Set<String> {
        val sp = prefs(context)
        cachedHidden?.let { return it }
        val loaded = sp.getStringSet(KEY_HIDDEN_APPS, null)
        val snapshot = if (loaded.isNullOrEmpty()) emptySet()
            else Collections.unmodifiableSet(HashSet(loaded))
        cachedHidden = snapshot
        return snapshot
    }

    @JvmStatic
    fun isHidden(context: Context, component: ComponentName): Boolean =
        getHiddenComponents(context).contains(component.flattenToString())

    @JvmStatic
    fun setHidden(context: Context, component: ComponentName, hidden: Boolean) {
        val current = HashSet(getHiddenComponents(context))
        val flat = component.flattenToString()
        if (hidden) current.add(flat) else current.remove(flat)
        setHiddenComponents(context, current)
    }

    @JvmStatic
    fun setHiddenComponents(context: Context, components: Set<String>) {
        val sp = prefs(context)
        val copy = HashSet(components)
        cachedHidden = if (copy.isEmpty()) emptySet() else Collections.unmodifiableSet(HashSet(copy))
        sp.edit().putStringSet(KEY_HIDDEN_APPS, copy).apply()
    }
}
