package com.lifeops.briefing

import android.content.Context
import com.lifeops.briefing.ai.AiKind
import com.lifeops.briefing.ai.AiSettings
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import java.util.Properties

/** Single place that opens the EncryptedSharedPreferences holding the panel
 * base URL and auth token -- OpenPanelAction/LifeOpsComputeWorker/
 * CompleteTaskAction (read) and the settings screen (write) all go through
 * this so they can't disagree on how it's stored. Encrypted because the
 * token is a real credential (WEB_TOKEN) used for the next-tasks pull/
 * complete calls. */
object WidgetConfigStore {
    private fun open(context: Context) = EncryptedSharedPreferences.create(
        context,
        WidgetKeys.CONFIG_PREFS_NAME,
        MasterKey.Builder(context).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build(),
        EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
        EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
    )

    // Defense in depth alongside data_extraction_rules.xml/backup_rules.xml:
    // if an undecryptable prefs file ever ends up on disk again (a restored
    // backup predating those rules, a corrupted write, etc.), the Keystore
    // throws on the FIRST read/write, not just once -- so without this the
    // app is permanently crash-looped until someone manually clears app data.
    // Wipe the file and start fresh instead of taking the whole app down.
    //
    // Nullable return: if the RETRY also throws (a genuinely broken
    // Keystore/StrongBox, not just a stale file -- rare but real on some
    // OEM devices), there's nothing more we can do here. Every caller
    // treats null as "not configured yet" rather than crashing -- this used
    // to propagate uncaught into SettingsActivity (the app's only launcher
    // activity), OpenPanelAction, LifeOpsComputeWorker, and
    // BriefingFcmService.onNewToken's bare coroutine launch, any one of
    // which crashing the whole process on a broken Keystore.
    private fun prefs(context: Context): android.content.SharedPreferences? = try {
        open(context)
    } catch (e: Exception) {
        try {
            context.deleteSharedPreferences(WidgetKeys.CONFIG_PREFS_NAME)
            open(context)
        } catch (e2: Exception) {
            null
        }
    }

    fun getBaseUrl(context: Context): String? =
        prefs(context)?.getString(WidgetKeys.KEY_BASE_URL, null)?.trimEnd('/')?.takeIf { it.isNotBlank() }

    fun getToken(context: Context): String? =
        prefs(context)?.getString(WidgetKeys.KEY_TOKEN, null)?.takeIf { it.isNotBlank() }

    fun getYnabToken(context: Context): String? =
        prefs(context)?.getString(WidgetKeys.KEY_YNAB_TOKEN, null)?.takeIf { it.isNotBlank() }

    fun getAnthropicApiKey(context: Context): String? =
        prefs(context)?.getString(WidgetKeys.KEY_ANTHROPIC_API_KEY, null)?.takeIf { it.isNotBlank() }

    /** The model Refresh and the weekly digest ask. */
    fun getAiSettings(context: Context): AiSettings {
        val stored = prefs(context)
        fun get(key: String) = stored?.getString(key, null).orEmpty()
        return AiSettings(
            kind = AiKind.entries.find { it.name == get(WidgetKeys.KEY_AI_KIND) } ?: AiKind.ANTHROPIC,
            anthropicKey = get(WidgetKeys.KEY_ANTHROPIC_API_KEY),
            anthropicModel = get(WidgetKeys.KEY_ANTHROPIC_MODEL),
            openAiKey = get(WidgetKeys.KEY_OPENAI_API_KEY),
            openAiBaseUrl = get(WidgetKeys.KEY_OPENAI_BASE_URL),
            openAiModel = get(WidgetKeys.KEY_OPENAI_MODEL),
            // The panel's own address and token; not saved a second time.
            planUrl = getBaseUrl(context).orEmpty(),
            planToken = getToken(context).orEmpty(),
        )
    }

    fun saveAiSettings(context: Context, ai: AiSettings) {
        prefs(context)?.edit()
            ?.putString(WidgetKeys.KEY_AI_KIND, ai.kind.name)
            ?.putString(WidgetKeys.KEY_ANTHROPIC_API_KEY, ai.anthropicKey)
            ?.putString(WidgetKeys.KEY_ANTHROPIC_MODEL, ai.anthropicModel)
            ?.putString(WidgetKeys.KEY_OPENAI_API_KEY, ai.openAiKey)
            ?.putString(WidgetKeys.KEY_OPENAI_BASE_URL, ai.openAiBaseUrl)
            ?.putString(WidgetKeys.KEY_OPENAI_MODEL, ai.openAiModel)
            ?.apply()
    }

    fun getYnabBudget(context: Context): String =
        prefs(context)?.getString(WidgetKeys.KEY_YNAB_BUDGET, null)?.takeIf { it.isNotBlank() } ?: "last-used"

    // Mirrors lifeops/config.py's DISCRETIONARY env var default
    // ("Shopping,Entertainment,Eating Out,Shows,Splurge") so the phone-side
    // YnabRefresh sums the same categories the server does for
    // discretionary_current_dollars, instead of a single hardcoded name that
    // could silently diverge from the server's (possibly overridden) set.
    const val DEFAULT_YNAB_DISCRETIONARY_CATEGORIES = "Shopping,Entertainment,Eating Out,Shows,Splurge"

    // Raw, original-case string for round-tripping through the settings
    // screen's text field -- comparisons against category names should go
    // through [getYnabDiscretionaryCategories] instead, which normalizes.
    fun getYnabDiscretionaryCategoriesRaw(context: Context): String =
        prefs(context)?.getString(WidgetKeys.KEY_YNAB_DISCRETIONARY_CATEGORIES, null)
            ?.takeIf { it.isNotBlank() } ?: DEFAULT_YNAB_DISCRETIONARY_CATEGORIES

    fun getYnabDiscretionaryCategories(context: Context): List<String> =
        parseCategoryNames(getYnabDiscretionaryCategoriesRaw(context)).map { it.lowercase() }

    fun save(
        context: Context, baseUrl: String, token: String, ynabToken: String, ynabBudget: String,
        ynabDiscretionaryCategories: String, anthropicApiKey: String = getAnthropicApiKey(context).orEmpty(),
    ) {
        prefs(context)?.edit()
            ?.putString(WidgetKeys.KEY_BASE_URL, baseUrl.trimEnd('/'))
            ?.putString(WidgetKeys.KEY_TOKEN, token)
            ?.putString(WidgetKeys.KEY_YNAB_TOKEN, ynabToken)
            ?.putString(WidgetKeys.KEY_YNAB_BUDGET, ynabBudget.ifBlank { "last-used" })
            ?.putString(
                WidgetKeys.KEY_YNAB_DISCRETIONARY_CATEGORIES,
                ynabDiscretionaryCategories.ifBlank { DEFAULT_YNAB_DISCRETIONARY_CATEGORIES },
            )
            ?.putString(WidgetKeys.KEY_ANTHROPIC_API_KEY, anthropicApiKey)
            ?.apply()
    }

    /** A key the user typed for a service, such as a travel-time source. */
    fun getSecret(context: Context, name: String): String? =
        prefs(context)?.getString(name, null)?.takeIf { it.isNotBlank() }

    fun saveSecret(context: Context, name: String, value: String) {
        prefs(context)?.edit()?.putString(name, value)?.apply()
    }

    /** The user's own key for the Guardian, for the daily briefing. */
    fun getGuardianKey(context: Context): String = getSecret(context, "guardian_key").orEmpty()

    fun saveGuardianKey(context: Context, key: String) {
        saveSecret(context, "guardian_key", key)
    }

    /** The computer's pairing secret for sync; see PhoneCloud. */
    fun getSyncKey(context: Context): String? =
        prefs(context)?.getString("sync_key", null)?.takeIf { it.isNotBlank() }

    fun saveSyncKey(context: Context, key: String?) {
        prefs(context)?.edit()?.putString("sync_key", key)?.apply()
    }

    fun getFlowSavvyBaseUrl(context: Context): String? =
        prefs(context)?.getString(WidgetKeys.KEY_FLOWSAVVY_BASE_URL, null)?.trimEnd('/')?.takeIf { it.isNotBlank() }

    fun getFlowSavvyToken(context: Context): String? =
        prefs(context)?.getString(WidgetKeys.KEY_FLOWSAVVY_TOKEN, null)?.takeIf { it.isNotBlank() }

    fun saveFlowSavvyConfig(context: Context, baseUrl: String, token: String) {
        prefs(context)?.edit()
            ?.putString(WidgetKeys.KEY_FLOWSAVVY_BASE_URL, baseUrl.trimEnd('/'))
            ?.putString(WidgetKeys.KEY_FLOWSAVVY_TOKEN, token)
            ?.apply()
    }

    /** Interim/dev-testing config path for FlowSavvy's base URL/token,
     * mirroring [importYnabConfigFileIfPresent]'s existing sideload
     * mechanism exactly (same "drop a properties file into the app's files
     * dir, import once, delete it" shape). `SettingsActivity` now also has
     * real UI fields for these two values that call [saveFlowSavvyConfig]
     * directly -- this sideload path stays as a secondary way to set them
     * (e.g. scripted device setup) and shows up in those fields on next
     * load, same as anything else in this store. Without either path,
     * [LifeOpsComputeWorker] has no FlowSavvy credentials to read and its
     * on-device compute tick no-ops entirely -- see its `doWork`'s
     * config-missing early return. */
    fun importFlowSavvyConfigFileIfPresent(context: Context): Boolean {
        val file = context.filesDir.resolve("flowsavvy_local_import.properties")
        if (!file.exists()) return false
        val props = Properties()
        file.inputStream().use { props.load(it) }
        val importedBaseUrl = props.getProperty("FLOWSAVVY_BASE_URL")?.takeIf { it.isNotBlank() }
        val importedToken = props.getProperty("FLOWSAVVY_TOKEN")?.takeIf { it.isNotBlank() }
        if (importedBaseUrl == null && importedToken == null) {
            file.delete()
            return false
        }
        saveFlowSavvyConfig(
            context,
            baseUrl = importedBaseUrl ?: getFlowSavvyBaseUrl(context).orEmpty(),
            token = importedToken ?: getFlowSavvyToken(context).orEmpty(),
        )
        file.delete()
        return true
    }

    fun importYnabConfigFileIfPresent(context: Context): Boolean {
        val file = context.filesDir.resolve("ynab_local_import.properties")
        if (!file.exists()) return false
        val props = Properties()
        file.inputStream().use { props.load(it) }
        val importedToken = props.getProperty("YNAB_TOKEN")?.takeIf { it.isNotBlank() }
        val importedBudget = props.getProperty("YNAB_BUDGET")?.takeIf { it.isNotBlank() }
        val importedDiscretionary = props.getProperty("YNAB_DISCRETIONARY_CATEGORIES")?.takeIf { it.isNotBlank() }
        if (importedToken == null && importedBudget == null && importedDiscretionary == null) {
            file.delete()
            return false
        }
        save(
            context = context,
            baseUrl = getBaseUrl(context) ?: "",
            token = getToken(context) ?: "",
            ynabToken = importedToken ?: getYnabToken(context).orEmpty(),
            ynabBudget = importedBudget ?: getYnabBudget(context),
            ynabDiscretionaryCategories = importedDiscretionary ?: getYnabDiscretionaryCategoriesRaw(context),
        )
        file.delete()
        return true
    }
}
