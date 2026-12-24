package dev.freezerx.common.config

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** Everything the module needs to know: global settings plus per-app rules. */
@Serializable
data class ModuleConfig(
    val schemaVersion: Int = ModuleConfig.SCHEMA_VERSION,
    val global: GlobalConfig = GlobalConfig(),
    /** Keyed by package name. Packages without an entry use [AppRule] defaults. */
    val rules: Map<String, AppRule> = emptyMap(),
) {
    /** Returns the rule for a package, falling back to defaults. */
    fun ruleFor(packageName: String): AppRule = rules[packageName] ?: AppRule(packageName = packageName)

    /** True when apps belonging to this Android user are managed. */
    fun isUserEnabled(userId: Int): Boolean = global.enabledUsers.contains(userId)

    /**
     * A copy with out-of-range values replaced by defaults. This runs on every config that
     * arrives from the UI, because a hand-edited export must never stall system_server.
     */
    fun sanitized(): Sanitized {
        val fixes = ArrayList<String>()
        var g = global
        if (g.backgroundDelayMs !in RANGE_MS) { fixes += "backgroundDelayMs"; g = g.copy(backgroundDelayMs = 3_000) }
        if (g.screenOffDelayMs !in RANGE_MS) { fixes += "screenOffDelayMs"; g = g.copy(screenOffDelayMs = 1_000) }
        if (g.tempThawMs !in RANGE_MS) { fixes += "tempThawMs"; g = g.copy(tempThawMs = 3_000) }
        if (g.pushThawMs !in RANGE_MS) { fixes += "pushThawMs"; g = g.copy(pushThawMs = 15_000) }
        if (g.networkThawMs !in RANGE_MS) { fixes += "networkThawMs"; g = g.copy(networkThawMs = 8_000) }
        if (g.maxFreezeAttempts !in 1..10) { fixes += "maxFreezeAttempts"; g = g.copy(maxFreezeAttempts = 3) }
        if (g.enabledUsers.isEmpty()) { fixes += "enabledUsers"; g = g.copy(enabledUsers = setOf(0)) }
        val rules = rules.filterKeys { it.isNotBlank() }.mapValues { (name, rule) ->
            if (rule.packageName == name) rule else rule.copy(packageName = name)
        }
        return Sanitized(ModuleConfig(global = g, rules = rules), fixes)
    }

    /** A config plus the names of the fields that had to be corrected. */
    class Sanitized(val config: ModuleConfig, val correctedFields: List<String>)

    companion object {
        const val SCHEMA_VERSION = 1
        private val RANGE_MS = 500..600_000L
    }
}

/** Encodes and decodes [ModuleConfig] as JSON, tolerating unknown keys and missing fields. */
object ConfigCodec {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
    }

    fun encode(config: ModuleConfig): String = json.encodeToString(config)

    /**
     * Decodes config text. Succeeds with a sanitized config when the text is valid JSON of a
     * supported schema version; fails for malformed text or an unknown schema version, in which
     * case the caller must keep using its previous config.
     */
    fun decode(text: String): Result<ModuleConfig> = runCatching {
        val raw = json.decodeFromString<ModuleConfig>(text)
        require(raw.schemaVersion <= ModuleConfig.SCHEMA_VERSION) {
            "config schema ${raw.schemaVersion} is newer than the module understands (${ModuleConfig.SCHEMA_VERSION})"
        }
        raw.sanitized().config
    }

    /** Replaces the per-app rules of [base] with those of [patch], leaving global settings alone. */
    fun withRules(base: ModuleConfig, patch: Map<String, AppRule>): ModuleConfig =
        base.copy(rules = base.rules + patch)
}
