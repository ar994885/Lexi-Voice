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
    private val onUtteranceError: ((String, Int) -> Unit)? = null
) {
    private val poolMutex = Mutex()
    private val instances = ConcurrentHashMap<String, TextToSpeech>()
    private val engineLabels = ConcurrentHashMap<String, String>()
    private val synthListeners = ConcurrentHashMap<String, CompletableDeferred<Boolean>>()

    suspend fun discoverAllEnginesAndVoices(
        primaryEngine: TextToSpeech?,
        primaryPackage: String,
        installedEngines: List<TtsEngineOption>
    ): List<TtsVoiceOption> = withContext(Dispatchers.Main) {
        val allVoices = mutableListOf<TtsVoiceOption>()
        installedEngines.forEach { opt ->
            engineLabels[opt.packageName] = opt.label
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
            val label = engineLabels[pkg]
                ?: installedEngines.firstOrNull { it.packageName == pkg }?.label
                ?: pkg.substringAfterLast('.')
            val engine = if (pkg == primaryPackage && primaryEngine != null) {
                primaryEngine
            } else {
                getOrInitEngine(pkg)
            } ?: continue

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

            // A voice that needs the network is not a voice this build will ever use. It is
            // dropped here, at the only place voices enter the app, so the cast picker, the
            // automatic assignment, live narration and export all inherit the rule instead
            // of each having to remember it. A book read in airplane mode then behaves
            // exactly like a book read online.
            allVoices.addAll(engineVoices.filterNot { it.isNetworkRequired })
        }

        allVoices.distinctBy { "${it.enginePackage}::${it.name}" }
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
            override fun onStart(utteranceId: String?) = Unit

            override fun onDone(utteranceId: String?) {
                val id = utteranceId ?: return
                synthListeners.remove(id)?.complete(true)
                onUtteranceDone?.invoke(id)
            }

            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) {
                val id = utteranceId ?: return
                synthListeners.remove(id)?.complete(false)
                onUtteranceError?.invoke(id, TextToSpeech.ERROR)
            }

            override fun onError(utteranceId: String?, errorCode: Int) {
                val id = utteranceId ?: return
                synthListeners.remove(id)?.complete(false)
                onUtteranceError?.invoke(id, errorCode)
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
        fallbackEngine: TextToSpeech? = null
    ): Boolean {
        val engine = (if (enginePackage.isNotBlank()) getOrInitEngine(enginePackage) else null)
            ?: fallbackEngine
            ?: getOrInitEngine("")
            ?: return false

        return withContext(Dispatchers.Main) {
            configureVoiceAndLocale(engine, voiceName, localeTag)
            engine.setSpeechRate(speechRate.coerceIn(0.5f, 3.0f))
            engine.setPitch(pitch.coerceIn(0.5f, 2.0f))
            val params = Bundle().apply {
                putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, 1.0f)
            }
            val res = engine.speak(text, TextToSpeech.QUEUE_FLUSH, params, utteranceId)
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
        synthListeners.values.forEach { it.complete(false) }
        synthListeners.clear()
    }

    fun shutdownAll(exceptInstance: TextToSpeech? = null) {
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
