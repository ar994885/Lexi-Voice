package com.example.tts

import android.content.Context
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * Pools initialized [TextToSpeech] instances across all speech engines installed on the device
 * and discovers every voice across engines and languages/locales so characters can speak
 * using distinct voices from different TTS engines and locales without re-init stalls.
 */
class MultiEngineTtsPool(
    private val context: Context,
    private val onUtteranceDone: ((String) -> Unit)? = null,
    private val onUtteranceError: ((String, Int) -> Unit)? = null,
    /**
     * Called when a pooled engine actually starts speaking an utterance. The live queue
     * needs this because submitting an utterance says nothing about when it is heard.
     */
    private val onUtteranceStarted: ((String) -> Unit)? = null,
    /** Engine-reported word ranges, for engines speaking through the pool. */
    private val onRangeStart: ((String, Int, Int) -> Unit)? = null
) {
    private val poolMutex = Mutex()
    private val instances = ConcurrentHashMap<String, TextToSpeech>()
    private val engineLabels = ConcurrentHashMap<String, String>()
    private val synthListeners = ConcurrentHashMap<String, CompletableDeferred<Boolean>>()
    private val strictSynthOutcomes = ConcurrentHashMap<String, CompletableDeferred<PoolUtteranceOutcome>>()

    private sealed class PoolUtteranceOutcome {
        data object Done : PoolUtteranceOutcome()
        data class Error(val errorCode: Int, val interrupted: Boolean = false) : PoolUtteranceOutcome()
    }

    sealed class PoolSynthesisResult {
        data class Success(val utteranceId: String, val wavFile: File) : PoolSynthesisResult()
        data class Failure(
            val utteranceId: String,
            val code: com.example.export.FailureCode,
            val reason: String,
            val isTransient: Boolean
        ) : PoolSynthesisResult()
    }

    /** Voices plus one status row per engine, so the picker can explain an empty engine. */
    data class Catalog(
        val voices: List<TtsVoiceOption> = emptyList(),
        val engines: List<TtsEngineCatalog> = emptyList()
    )

    suspend fun discoverAllEnginesAndVoices(
        primaryEngine: TextToSpeech?,
        primaryPackage: String,
        installedEngines: List<TtsEngineOption>
    ): Catalog = withContext(Dispatchers.Main) {
        val allVoices = mutableListOf<TtsVoiceOption>()
        val catalogs = mutableListOf<TtsEngineCatalog>()
        // Two engines can report the same label ("Marmalade" and its debug build both
        // say "Marmalade"). Where that happens the package name is appended, so the
        // picker's chips are never two identical buttons.
        val labelCounts = installedEngines.groupingBy { it.label.trim() }.eachCount()
        fun uniqueLabel(opt: TtsEngineOption): String {
            val raw = opt.label.trim().ifBlank { opt.packageName.substringAfterLast('.') }
            val shared = (labelCounts[raw] ?: 0) > 1
            return if (shared) "$raw · ${opt.packageName}" else raw
        }
        installedEngines.forEach { opt ->
            engineLabels[opt.packageName] = uniqueLabel(opt)
        }

        if (primaryEngine != null && primaryPackage.isNotBlank()) {
            instances[primaryPackage] = primaryEngine
        }

        val packagesToProbe = if (installedEngines.isNotEmpty()) {
            installedEngines.map { it.packageName }
        } else if (primaryPackage.isNotBlank()) {
            listOf(primaryPackage)
        } else {
            emptyList()
        }

        for (pkg in packagesToProbe) {
            val option = installedEngines.firstOrNull { it.packageName == pkg }
            val label = engineLabels[pkg]
                ?: option?.label
                ?: pkg.substringAfterLast('.')
            val engine = if (pkg == primaryPackage && primaryEngine != null) {
                primaryEngine
            } else {
                getOrInitEngine(pkg)
            }
            if (engine == null) {
                // Installed, enabled, and still unusable. Say so instead of letting the
                // engine vanish from the picker as if it were not on the device.
                catalogs.add(
                    TtsEngineCatalog(
                        enginePackage = pkg,
                        engineLabel = label,
                        errorMessage = "This engine did not start. Open Android's text-to-speech " +
                            "settings, check that it is installed and not disabled there, then reload."
                    )
                )
                continue
            }

            fun collect(): List<TtsVoiceOption> = runCatching {
                engine.voices.orEmpty()
                    .sortedWith(compareBy({ it.locale.displayName }, { it.name }))
                    .map { v ->
                        TtsVoiceOption(
                            name = v.name,
                            localeTag = v.locale.toLanguageTag(),
                            displayLocale = v.locale.displayName.ifBlank { v.locale.toLanguageTag() },
                            isNetworkRequired = v.isNetworkConnectionRequired,
                            enginePackage = pkg,
                            engineLabel = label
                        )
                    }
            }.getOrDefault(emptyList())

            var engineVoices = collect()

            // An engine only lists voices for languages it has been asked about. Several
            // report nothing at all until setLanguage() has succeeded for one of their
            // languages, which is why a phone with four engines could show one. Walk the
            // engine's own language list the way the system's TTS settings page does.
            if (engineVoices.isEmpty()) {
                runCatching {
                    engine.availableLanguages.orEmpty().forEach { lang ->
                        runCatching { engine.setLanguage(lang) }
                    }
                }
                engineVoices = collect()
            }

            // Still nothing: the engine is installed and initialised, so it belongs in the
            // list anyway. One entry with an empty voice name means "this engine's default
            // voice" — setLanguage/voice are left alone at speak time and the engine picks.
            if (engineVoices.isEmpty()) {
                engineVoices = listOf(
                    TtsVoiceOption(
                        name = "",
                        localeTag = runCatching { engine.voice?.locale?.toLanguageTag() }
                            .getOrNull().orEmpty(),
                        displayLocale = "Default voice",
                        isNetworkRequired = false,
                        enginePackage = pkg,
                        engineLabel = label
                    )
                )
            }

            // Gemini voices stay out: they are a separate, account-backed service rather
            // than an on-device engine voice, and this build never offers them.
            engineVoices = engineVoices.filterNot { voice ->
                voice.name.contains("gemini", ignoreCase = true) ||
                    voice.engineLabel.contains("gemini", ignoreCase = true)
            }

            // A network voice is listed, not dropped: an engine whose only voices need the
            // network (Edge, for one) then still appears, labelled "Needs internet" in the
            // picker. Dropping them here is what made that engine disappear entirely.
            allVoices.addAll(engineVoices)
            catalogs.add(
                TtsEngineCatalog(
                    enginePackage = pkg,
                    engineLabel = label,
                    voiceCount = engineVoices.size,
                    networkVoiceCount = engineVoices.count { it.isNetworkRequired },
                    errorMessage = if (engineVoices.isEmpty()) {
                        "This engine is installed but reported no voices for any language."
                    } else {
                        ""
                    }
                )
            )
        }

        Catalog(
            voices = allVoices.distinctBy { "${it.enginePackage}::${it.name}" },
            engines = catalogs
        )
    }

    suspend fun getOrInitEngine(enginePackage: String): TextToSpeech? {
        val cleanPkg = enginePackage.trim()
        instances[cleanPkg]?.let { return it }

        return poolMutex.withLock {
            instances[cleanPkg]?.let { return@withLock it }
            withContext(Dispatchers.Main) {
                val initDeferred = CompletableDeferred<Int>()
                var createdEngine: TextToSpeech? = null
                val listener = TextToSpeech.OnInitListener { status ->
                    initDeferred.complete(status)
                }
                createdEngine = if (cleanPkg.isNotEmpty()) {
                    TextToSpeech(context.applicationContext, listener, cleanPkg)
                } else {
                    TextToSpeech(context.applicationContext, listener)
                }
                val status = withTimeoutOrNull(8_000L) { initDeferred.await() }
                    ?: TextToSpeech.ERROR
                if (status == TextToSpeech.SUCCESS && createdEngine != null) {
                    attachProgressListener(createdEngine)
                    // An engine lists no voices until it has been given a language. This is
                    // why only the primary engine's voices used to appear: every other engine
                    // was initialised, asked for `voices`, and answered with an empty list.
                    // Settings → Listening & voices does exactly this before it draws its list.
                    runCatching { createdEngine.setLanguage(Locale.getDefault()) }
                    runCatching {
                        if (createdEngine.voices.isNullOrEmpty()) {
                            createdEngine.setLanguage(Locale.US)
                        }
                    }
                    val resolvedKey = cleanPkg.ifEmpty {
                        runCatching { createdEngine.defaultEngine.orEmpty() }.getOrDefault("")
                    }
                    if (resolvedKey.isNotEmpty()) {
                        instances[resolvedKey] = createdEngine
                    }
                    instances[cleanPkg] = createdEngine
                    createdEngine
                } else {
                    runCatching { createdEngine?.shutdown() }
                    null
                }
            }
        }
    }

    fun registerPrimaryEngine(enginePackage: String, engine: TextToSpeech, label: String = "") {
        if (enginePackage.isNotBlank()) {
            instances[enginePackage] = engine
            if (label.isNotBlank()) engineLabels[enginePackage] = label
        }
    }

    private fun attachProgressListener(engine: TextToSpeech) {
        engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {
                val id = utteranceId ?: return
                onUtteranceStarted?.invoke(id)
            }

            /**
             * Binder thread, offsets into the text this engine was given. Handed
             * straight to the service, which maps and coalesces on the main thread.
             */
            override fun onRangeStart(utteranceId: String?, start: Int, end: Int, frame: Int) {
                val id = utteranceId ?: return
                onRangeStart?.invoke(id, start, end)
            }

            override fun onDone(utteranceId: String?) {
                val id = utteranceId ?: return
                strictSynthOutcomes.remove(id)?.complete(PoolUtteranceOutcome.Done)
                synthListeners.remove(id)?.complete(true)
                onUtteranceDone?.invoke(id)
            }

            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) {
                val id = utteranceId ?: return
                strictSynthOutcomes.remove(id)?.complete(PoolUtteranceOutcome.Error(TextToSpeech.ERROR))
                synthListeners.remove(id)?.complete(false)
                onUtteranceError?.invoke(id, TextToSpeech.ERROR)
            }

            override fun onError(utteranceId: String?, errorCode: Int) {
                val id = utteranceId ?: return
                strictSynthOutcomes.remove(id)?.complete(PoolUtteranceOutcome.Error(errorCode))
                synthListeners.remove(id)?.complete(false)
                onUtteranceError?.invoke(id, errorCode)
            }

            override fun onStop(utteranceId: String?, interrupted: Boolean) {
                val id = utteranceId ?: return
                strictSynthOutcomes.remove(id)?.complete(PoolUtteranceOutcome.Error(TextToSpeech.ERROR, interrupted = true))
                synthListeners.remove(id)?.complete(false)
                onUtteranceError?.invoke(id, TextToSpeech.ERROR)
            }
        })
    }

    suspend fun speak(
        text: String,
        enginePackage: String,
        voiceName: String,
        localeTag: String,
        speechRate: Float,
        pitch: Float,
        utteranceId: String,
        fallbackEngine: TextToSpeech? = null,
        /**
         * QUEUE_FLUSH (default, unchanged) or QUEUE_ADD for a run of identical voice
         * configuration. A run only ever ADDs to an engine it already configured.
         */
        queueMode: Int = TextToSpeech.QUEUE_FLUSH,
        /**
         * False for utterances queued behind others of the same run: setting voice, rate
         * or pitch flushes the engine's queue, which is exactly what gapless playback is
         * trying to avoid.
         */
        configureVoice: Boolean = true
    ): Boolean {
        val engine = (if (enginePackage.isNotBlank()) getOrInitEngine(enginePackage) else null)
            ?: fallbackEngine
            ?: getOrInitEngine("")
            ?: return false

        return withContext(Dispatchers.Main) {
            if (configureVoice) {
                configureVoiceAndLocale(engine, voiceName, localeTag)
                engine.setSpeechRate(speechRate.coerceIn(0.5f, 3.0f))
                engine.setPitch(pitch.coerceIn(0.5f, 2.0f))
            }
            val params = Bundle().apply {
                putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, 1.0f)
            }
            val res = engine.speak(text, queueMode, params, utteranceId)
            res == TextToSpeech.SUCCESS
        }
    }

    suspend fun synthesizeToFile(
        text: String,
        enginePackage: String,
        voiceName: String,
        localeTag: String,
        speechRate: Float,
        pitch: Float,
        destFile: File,
        utteranceId: String,
        timeoutMs: Long = 90_000L
    ): Boolean {
        val engine = getOrInitEngine(enginePackage)
            ?: getOrInitEngine("")
            ?: return false

        val deferred = CompletableDeferred<Boolean>()
        synthListeners[utteranceId] = deferred

        val started = withContext(Dispatchers.Main) {
            configureVoiceAndLocale(engine, voiceName, localeTag)
            engine.setSpeechRate(speechRate.coerceIn(0.5f, 3.0f))
            engine.setPitch(pitch.coerceIn(0.5f, 2.0f))
            val res = engine.synthesizeToFile(text, Bundle(), destFile, utteranceId)
            res == TextToSpeech.SUCCESS
        }
        if (!started) {
            synthListeners.remove(utteranceId)
            return false
        }

        val ok = withTimeoutOrNull(timeoutMs) { deferred.await() } ?: false
        synthListeners.remove(utteranceId)
        return ok && destFile.exists() && destFile.length() > 44L
    }

    /**
     * Strict character synthesis for MP3 export (E2).
     * Never silently falls back to the system default engine when [enginePackage] is explicitly set,
     * nor to a different voice when [requireExactVoice] is true and the engine exposes its voice list.
     */
    suspend fun synthesizeToFileStrict(
        text: String,
        enginePackage: String,
        voiceName: String,
        localeTag: String,
        speechRate: Float,
        pitch: Float,
        destFile: File,
        utteranceId: String,
        requireExactEngine: Boolean,
        requireExactVoice: Boolean,
        timeoutMs: Long = 90_000L
    ): PoolSynthesisResult {
        val cleanPkg = enginePackage.trim()
        val engine = if (requireExactEngine && cleanPkg.isNotEmpty()) {
            getOrInitEngine(cleanPkg) ?: return PoolSynthesisResult.Failure(
                utteranceId = utteranceId,
                code = com.example.export.FailureCode.CHARACTER_ENGINE_UNAVAILABLE,
                reason = "Assigned character TTS engine '$cleanPkg' could not be initialized.",
                isTransient = false
            )
        } else {
            getOrInitEngine(cleanPkg)
                ?: getOrInitEngine("")
                ?: return PoolSynthesisResult.Failure(
                    utteranceId = utteranceId,
                    code = com.example.export.FailureCode.CHARACTER_ENGINE_UNAVAILABLE,
                    reason = "Assigned character TTS engine '$cleanPkg' is unavailable.",
                    isTransient = false
                )
        }

        val deferred = CompletableDeferred<PoolUtteranceOutcome>()
        strictSynthOutcomes[utteranceId] = deferred

        val configResult: String? = withContext(Dispatchers.Main) {
            if (voiceName.isNotBlank()) {
                val voices = runCatching { engine.voices }.getOrNull()
                val match = voices?.firstOrNull { it.name == voiceName }
                if (match != null) {
                    val vRes = runCatching { engine.setVoice(match) }.getOrDefault(TextToSpeech.ERROR)
                    if (requireExactVoice && vRes != TextToSpeech.SUCCESS) {
                        return@withContext "Assigned voice '$voiceName' was rejected by '$cleanPkg'."
                    }
                } else {
                    if (requireExactVoice && !voices.isNullOrEmpty()) {
                        return@withContext "Assigned voice '$voiceName' is not installed on '$cleanPkg'."
                    }
                    if (localeTag.isNotBlank()) {
                        runCatching { engine.language = Locale.forLanguageTag(localeTag) }
                    }
                }
            } else if (localeTag.isNotBlank()) {
                runCatching { engine.language = Locale.forLanguageTag(localeTag) }
            }
            engine.setSpeechRate(speechRate.coerceIn(0.5f, 3.0f))
            engine.setPitch(pitch.coerceIn(0.5f, 2.0f))
            val res = engine.synthesizeToFile(text, Bundle(), destFile, utteranceId)
            if (res == TextToSpeech.SUCCESS) null else "TTS engine failed to enqueue synthesis (code=$res)."
        }

        if (configResult != null) {
            strictSynthOutcomes.remove(utteranceId)
            val isVoiceError = configResult.contains("Assigned voice", ignoreCase = true)
            return PoolSynthesisResult.Failure(
                utteranceId = utteranceId,
                code = if (isVoiceError) {
                    com.example.export.FailureCode.CHARACTER_VOICE_UNAVAILABLE
                } else {
                    com.example.export.FailureCode.TTS_START_FAILED
                },
                reason = configResult,
                isTransient = !isVoiceError
            )
        }

        val outcome = withTimeoutOrNull(timeoutMs) { deferred.await() }
        strictSynthOutcomes.remove(utteranceId)

        return when (outcome) {
            null -> {
                withContext(Dispatchers.Main) {
                    runCatching { engine.stop() }
                }
                PoolSynthesisResult.Failure(
                    utteranceId = utteranceId,
                    code = com.example.export.FailureCode.TTS_TIMEOUT,
                    reason = "TTS synthesis timed out after ${timeoutMs / 1000L}s.",
                    isTransient = true
                )
            }
            is PoolUtteranceOutcome.Error -> {
                val mapped = if (outcome.interrupted) {
                    com.example.export.FailureCode.TTS_ERROR_SYNTHESIS
                } else {
                    com.example.export.ExportFailureMessages.fromAndroidTtsError(outcome.errorCode)
                }
                PoolSynthesisResult.Failure(
                    utteranceId = utteranceId,
                    code = mapped,
                    reason = com.example.export.ExportFailureMessages.humanReadableReason(
                        com.example.export.FailureStage.TTS_SYNTHESIS,
                        mapped
                    ),
                    isTransient = com.example.export.ExportFailureMessages.isTransientTtsFailure(mapped)
                )
            }
            PoolUtteranceOutcome.Done -> {
                PoolSynthesisResult.Success(utteranceId, destFile)
            }
        }
    }

    suspend fun resetEngine(enginePackage: String) {
        val cleanPkg = enginePackage.trim()
        poolMutex.withLock {
            val existing = instances.remove(cleanPkg) ?: return@withLock
            val toRemoveKeys = instances.entries.filter { it.value === existing }.map { it.key }
            toRemoveKeys.forEach { instances.remove(it) }
            withContext(Dispatchers.Main) {
                runCatching {
                    existing.stop()
                    existing.shutdown()
                }
            }
        }
    }

    private fun configureVoiceAndLocale(
        engine: TextToSpeech,
        voiceName: String,
        localeTag: String
    ) {
        val match = if (voiceName.isNotBlank()) {
            runCatching { engine.voices?.firstOrNull { it.name == voiceName } }.getOrNull()
        } else null

        if (match != null) {
            runCatching { engine.voice = match }
        } else if (localeTag.isNotBlank()) {
            runCatching { engine.language = Locale.forLanguageTag(localeTag) }
        }
    }

    fun labelForEngine(enginePackage: String): String {
        if (enginePackage.isBlank()) return ""
        return engineLabels[enginePackage] ?: enginePackage.substringAfterLast('.')
    }

    fun stopAll() {
        instances.values.forEach { engine ->
            runCatching { engine.stop() }
        }
        strictSynthOutcomes.values.forEach {
            it.complete(PoolUtteranceOutcome.Error(TextToSpeech.ERROR, interrupted = true))
        }
        strictSynthOutcomes.clear()
        synthListeners.values.forEach { it.complete(false) }
        synthListeners.clear()
    }

    fun shutdownAll(exceptInstance: TextToSpeech? = null) {
        strictSynthOutcomes.values.forEach {
            it.complete(PoolUtteranceOutcome.Error(TextToSpeech.ERROR, interrupted = true))
        }
        strictSynthOutcomes.clear()
        synthListeners.values.forEach { it.complete(false) }
        synthListeners.clear()
        val unique = instances.values.toSet()
        instances.clear()
        unique.forEach { engine ->
            if (engine !== exceptInstance) {
                runCatching {
                    engine.stop()
                    engine.shutdown()
                }
            }
        }
    }
}
