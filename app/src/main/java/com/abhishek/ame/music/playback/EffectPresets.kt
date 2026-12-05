package com.abhishek.ame.music.playback

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.util.UUID
import kotlin.math.abs

@Serializable
data class EffectPreset(
    val id: String,
    val name: String,
    val speed: Float,
    val pitch: Float,
    val reverbAmount: Float = 0f,
    val builtIn: Boolean = false,
) {
    fun matches(speed: Float, pitch: Float, reverb: Float): Boolean =
        abs(this.speed - speed) < 0.01f &&
            abs(this.pitch - pitch) < 0.01f &&
            abs(this.reverbAmount - reverb) < 0.01f
}

/** Built-in audio presets */
val BuiltInPresets = listOf(
    EffectPreset(
        id = "original",
        name = "Original",
        speed = 1.0f,
        pitch = 1.0f,
        reverbAmount = 0.0f,
        builtIn = true,
    ),
    EffectPreset(
        id = "slowed",
        name = "Slowed + Reverb",
        speed = 0.85f,
        pitch = 0.92f,
        reverbAmount = 0.55f,
        builtIn = true,
    ),
    EffectPreset(
        id = "sped_up",
        name = "Sped Up",
        speed = 1.25f,
        pitch = 1.25f,
        reverbAmount = 0.0f,
        builtIn = true,
    ),
)

class EffectPresetStore(context: Context) {
    private val appContext = context.applicationContext
    private val _presets = sharedFlow(appContext)
    val presets: StateFlow<List<EffectPreset>> = _presets.asStateFlow()

    fun save(name: String, speed: Float, pitch: Float, reverb: Float): EffectPreset {
        val preset = EffectPreset(
            id = UUID.randomUUID().toString(),
            name = name.trim().ifEmpty { "Custom Preset" },
            speed = speed,
            pitch = pitch,
            reverbAmount = reverb,
            builtIn = false,
        )
        val next = _presets.value + preset
        _presets.value = next
        persistCustom(appContext, next.filter { !it.builtIn })
        return preset
    }

    fun delete(id: String) {
        val next = _presets.value.filterNot { it.id == id && !it.builtIn }
        _presets.value = next
        persistCustom(appContext, next.filter { !it.builtIn })
    }

    companion object {
        private val serializer = ListSerializer(EffectPreset.serializer())
        private val json = Json { ignoreUnknownKeys = true }

        @Volatile
        private var sharedPresets: MutableStateFlow<List<EffectPreset>>? = null

        private fun prefs(context: Context) =
            context.applicationContext.getSharedPreferences("effect_presets", Context.MODE_PRIVATE)

        private fun sharedFlow(context: Context): MutableStateFlow<List<EffectPreset>> =
            sharedPresets ?: synchronized(this) {
                sharedPresets ?: MutableStateFlow(BuiltInPresets + loadCustom(context)).also {
                    sharedPresets = it
                }
            }

        private fun loadCustom(context: Context): List<EffectPreset> {
            val raw = prefs(context).getString("custom_presets", null) ?: return emptyList()
            return runCatching { json.decodeFromString(serializer, raw) }.getOrDefault(emptyList())
        }

        private fun persistCustom(context: Context, custom: List<EffectPreset>) {
            prefs(context).edit()
                .putString("custom_presets", json.encodeToString(serializer, custom))
                .apply()
        }

        /** Exports user-created effect presets for backup. */
        fun exportCustomPresets(context: Context): List<EffectPreset> = loadCustom(context)

        /** Replaces user-created effect presets from backup and updates live observers. */
        fun importCustomPresets(context: Context, presets: List<EffectPreset>) {
            val custom = presets.map { it.copy(builtIn = false) }
            persistCustom(context, custom)
            sharedFlow(context).value = BuiltInPresets + custom
        }
    }
}
