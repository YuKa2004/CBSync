package com.cbsync.app.media

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.cbsync.app.ble.DebugLog
import java.io.File
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class TtsBackend(val label: String) {
    SHERPA_ONNX("Sherpa-ONNX offline neural TTS"),
    ANDROID_TTS("Android TextToSpeech (fallback)"),
}

data class TtsStatus(
    val backend: TtsBackend = TtsBackend.ANDROID_TTS,
    val modelInstalled: Boolean = false,
    val modelType: String? = null,
    val modelDir: String? = null,
    val searchDirs: List<String> = emptyList(),
    val sherpaLibraryAvailable: Boolean = false,
    val androidTtsReady: Boolean = false,
    val speaking: Boolean = false,
    val lastError: String? = null,
)

/**
 * TTS abstraction for announcements.
 *
 * Primary engine: Sherpa-ONNX offline neural TTS (Piper/Kokoro). The runtime is loaded
 * reflectively so the app still builds/works when the ONNX dependency is not present, and the
 * voice model is discovered from app external/files storage (never bundled in git).
 *
 * Fallback: Android TextToSpeech. Both paths request
 * AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK before speech and release it when finished/cancelled.
 */
class TtsEngine(
    context: Context,
    private val log: DebugLog,
    private val scope: CoroutineScope,
) {
    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val audioManager = appContext.getSystemService(AudioManager::class.java)

    private val externalTtsDir: File =
        appContext.getExternalFilesDir("tts") ?: File(appContext.filesDir, "tts")
    private val internalTtsDir: File = File(appContext.filesDir, "tts")

    private val _status = MutableStateFlow(
        TtsStatus(searchDirs = listOf(externalTtsDir.absolutePath, internalTtsDir.absolutePath)),
    )
    val status: StateFlow<TtsStatus> = _status.asStateFlow()

    private val speechAttributes: AudioAttributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()

    private val focusLock = Any()
    private val trackLock = Any()
    private var focusRequest: AudioFocusRequest? = null

    private var androidTts: TextToSpeech? = null
    private var androidTtsReady: Boolean = false
    private var pendingAndroidText: String? = null

    @Volatile
    private var useSherpa: Boolean = false
    @Volatile
    private var sherpaTts: Any? = null
    private var sherpaModel: SherpaModel? = null

    private var speechJob: Job? = null
    private var modelRefreshJob: Job? = null
    private var audioTrack: AudioTrack? = null
    @Volatile
    private var speakGeneration: Long = 0L

    init {
        runCatching {
            externalTtsDir.mkdirs()
            internalTtsDir.mkdirs()
        }
        mainHandler.post { initAndroidTts() }
        refreshModelStatus()
    }

    fun speak(text: String) {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return
        mainHandler.post {
            speakGeneration++
            speechJob?.cancel()
            speechJob = null
            stopAudioTrack()
            androidTts?.stop()
            setSpeaking(false)
            if (useSherpa && sherpaTts != null) {
                speakSherpa(trimmed)
            } else {
                speakAndroidInternal(trimmed)
            }
        }
    }

    fun stop() {
        mainHandler.post { stopInternal() }
    }

    fun refreshModelStatus() {
        modelRefreshJob?.cancel()
        modelRefreshJob = scope.launch(Dispatchers.IO) {
            val libraryAvailable = runCatching {
                Class.forName("com.k2fsa.sherpa.onnx.OfflineTts")
            }.isSuccess
            val model = scanForModel()
            var engine: Any? = null
            var error: String? = null
            if (model != null) {
                if (!libraryAvailable) {
                    error = "Sherpa-ONNX runtime not bundled in this build"
                } else {
                    runCatching { createSherpaEngine(model) }
                        .onSuccess { engine = it }
                        .onFailure { error = it.message ?: it.javaClass.simpleName }
                }
            }
            mainHandler.post { applyModelStatus(model, engine, libraryAvailable, error) }
        }
    }

    fun shutdown() {
        speakGeneration++
        speechJob?.cancel()
        speechJob = null
        modelRefreshJob?.cancel()
        stopAudioTrack()
        runCatching {
            androidTts?.stop()
            androidTts?.shutdown()
        }
        androidTts = null
        androidTtsReady = false
        abandonAudioFocus()
    }

    // ---- Android TextToSpeech fallback ----

    private fun initAndroidTts() {
        if (androidTts != null) return
        val tts = TextToSpeech(appContext) { initStatus ->
            androidTtsReady = initStatus == TextToSpeech.SUCCESS
            val engine = androidTts
            if (androidTtsReady && engine != null) {
                runCatching {
                    engine.language = Locale.US
                    engine.setAudioAttributes(speechAttributes)
                    engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                        override fun onStart(utteranceId: String?) {
                            setSpeaking(true)
                        }

                        override fun onDone(utteranceId: String?) {
                            finishAndroidSpeech()
                        }

                        @Deprecated("Deprecated in Java")
                        override fun onError(utteranceId: String?) {
                            finishAndroidSpeech()
                        }

                        override fun onError(utteranceId: String?, errorCode: Int) {
                            log.add("TTS", "Android TTS error code=$errorCode")
                            finishAndroidSpeech()
                        }

                        override fun onStop(utteranceId: String?, interrupted: Boolean) {
                            finishAndroidSpeech()
                        }
                    })
                }.onFailure {
                    log.add("TTS", "Android TTS configuration failed: ${it.message}")
                }
                log.addOnce("tts-android-ready", "TTS", "Android TextToSpeech ready (fallback engine)")
                val pending = pendingAndroidText
                pendingAndroidText = null
                if (pending != null) mainHandler.post { speakAndroidInternal(pending) }
            } else {
                log.addOnce("tts-android-init-failed", "TTS", "Android TextToSpeech initialization failed")
            }
            _status.update { it.copy(androidTtsReady = androidTtsReady) }
        }
        androidTts = tts
    }

    private fun speakAndroidInternal(text: String) {
        val tts = androidTts
        if (!androidTtsReady || tts == null) {
            pendingAndroidText = text
            if (tts == null) initAndroidTts()
            log.add("TTS", "Android TTS not ready; announcement queued")
            return
        }
        requestAudioFocus()
        val utteranceId = "cbsync-${System.nanoTime()}"
        val result = tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, utteranceId)
        if (result == TextToSpeech.SUCCESS) {
            setSpeaking(true)
            log.add("TTS", "Android TTS speaking: \"$text\"")
        } else {
            setSpeaking(false)
            abandonAudioFocus()
            log.add("TTS", "Android TTS speak failed (code=$result)")
        }
    }

    private fun finishAndroidSpeech() {
        setSpeaking(false)
        abandonAudioFocus()
    }

    // ---- Sherpa-ONNX primary engine ----

    private fun speakSherpa(text: String) {
        val engine = sherpaTts ?: return
        val generation = speakGeneration
        val modelType = sherpaModel?.type ?: "ONNX"
        log.add("TTS", "Sherpa-ONNX ($modelType) speaking: \"$text\"")
        speechJob = scope.launch(Dispatchers.IO) {
            requestAudioFocus()
            setSpeaking(true)
            var fallbackText: String? = null
            try {
                val (samples, sampleRate) = generateSherpaAudio(engine, text)
                if (generation != speakGeneration) return@launch
                if (samples.isEmpty()) throw IllegalStateException("empty audio generated")
                playPcm(samples, sampleRate, generation)
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                if (generation == speakGeneration) {
                    log.add("TTS", "Sherpa-ONNX failed: ${t.message}; falling back to Android TTS")
                    useSherpa = false
                    sherpaTts = null
                    _status.update {
                        it.copy(
                            backend = TtsBackend.ANDROID_TTS,
                            lastError = "Sherpa failed: ${t.message ?: t.javaClass.simpleName}",
                        )
                    }
                    fallbackText = text
                }
            } finally {
                if (generation == speakGeneration) {
                    stopAudioTrack()
                    if (fallbackText == null) {
                        setSpeaking(false)
                        abandonAudioFocus()
                    }
                }
            }
            val fallback = fallbackText
            if (fallback != null) {
                mainHandler.post { speakAndroidInternal(fallback) }
            }
        }
    }

    private suspend fun playPcm(samples: FloatArray, sampleRate: Int, generation: Long) {
        val pcm = ShortArray(samples.size) { i ->
            (samples[i].coerceIn(-1f, 1f) * 32767f).toInt().toShort()
        }
        val rate = sampleRate.coerceAtLeast(8000)
        val track = AudioTrack.Builder()
            .setAudioAttributes(speechAttributes)
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(rate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build(),
            )
            .setBufferSizeInBytes(maxOf(pcm.size * 2, 16))
            .setTransferMode(AudioTrack.MODE_STATIC)
            .build()
        synchronized(trackLock) { audioTrack = track }
        try {
            if (generation != speakGeneration) return
            track.write(pcm, 0, pcm.size)
            track.play()
            val durationMs = pcm.size.toLong() * 1000L / rate
            delay(durationMs + 100L)
        } finally {
            synchronized(trackLock) {
                if (audioTrack === track) audioTrack = null
            }
            runCatching { track.stop() }
            runCatching { track.release() }
        }
    }

    private fun applyModelStatus(
        model: SherpaModel?,
        engine: Any?,
        libraryAvailable: Boolean,
        error: String?,
    ) {
        stopInternal()
        sherpaTts = engine
        sherpaModel = model
        useSherpa = engine != null
        val backend = if (engine != null) TtsBackend.SHERPA_ONNX else TtsBackend.ANDROID_TTS
        _status.update {
            it.copy(
                backend = backend,
                modelInstalled = model != null,
                modelType = model?.type,
                modelDir = model?.dir?.absolutePath,
                sherpaLibraryAvailable = libraryAvailable,
                androidTtsReady = androidTtsReady,
                speaking = false,
                lastError = if (engine == null) error else null,
            )
        }
        val message = when {
            engine != null ->
                "Sherpa-ONNX model loaded (${model?.type ?: "ONNX"}) from ${model?.dir?.absolutePath}"
            model != null && !libraryAvailable ->
                "ONNX voice model found at ${model.dir.absolutePath}, but Sherpa-ONNX runtime is not bundled; using Android TTS fallback"
            model != null ->
                "Sherpa-ONNX init failed (${error ?: "unknown error"}); using Android TTS fallback"
            else ->
                "No ONNX voice model installed in ${externalTtsDir.absolutePath}; using Android TTS fallback"
        }
        log.addOnce("tts-model-$message", "TTS", message)
    }

    private data class SherpaModel(
        val dir: File,
        val modelFile: File,
        val tokensFile: File,
        val dataDir: File?,
        val voicesFile: File?,
        val lexiconFile: File?,
        val type: String,
    )

    private fun scanForModel(): SherpaModel? {
        val bases = listOf(externalTtsDir, internalTtsDir).distinctBy { it.absolutePath }
        for (base in bases) {
            if (!base.exists()) continue
            val candidates = mutableListOf<File>()
            candidates += base
            val level1 = base.listFiles()?.filter { it.isDirectory }?.sortedBy { it.name }.orEmpty()
            level1.forEach { dir ->
                candidates += dir
                level2Dirs(dir).forEach { candidates += it }
            }
            for (dir in candidates.distinctBy { it.absolutePath }) {
                val modelFile = File(dir, "model.onnx")
                if (!modelFile.isFile) continue
                val tokensFile = File(dir, "tokens.txt")
                if (!tokensFile.isFile) continue
                val dataDir = File(dir, "espeak-ng-data").takeIf { it.isDirectory }
                val voicesFile = listOf("voices.bin", "voices-zh_en.bin")
                    .map { File(dir, it) }
                    .firstOrNull { it.isFile }
                val lexiconFile = listOf("lexicon.txt", "lexicon-us-en.txt")
                    .map { File(dir, it) }
                    .firstOrNull { it.isFile }
                val type = when {
                    voicesFile != null || dir.name.contains("kokoro", ignoreCase = true) -> "Kokoro"
                    else -> "Piper/VITS"
                }
                return SherpaModel(
                    dir = dir,
                    modelFile = modelFile,
                    tokensFile = tokensFile,
                    dataDir = dataDir,
                    voicesFile = voicesFile,
                    lexiconFile = lexiconFile,
                    type = type,
                )
            }
        }
        return null
    }

    private fun level2Dirs(dir: File): List<File> =
        dir.listFiles()?.filter { it.isDirectory }?.sortedBy { it.name }.orEmpty()

    private fun createSherpaEngine(model: SherpaModel): Any {
        val vitsCfg = newInstance("com.k2fsa.sherpa.onnx.OfflineTtsVitsModelConfig")
        setProperty(vitsCfg, "model", model.modelFile.absolutePath)
        setProperty(vitsCfg, "tokens", model.tokensFile.absolutePath)
        model.dataDir?.let { setPropertyIfAvailable(vitsCfg, "dataDir", it.absolutePath) }
        model.lexiconFile?.let { setPropertyIfAvailable(vitsCfg, "lexicon", it.absolutePath) }

        val kokoroCfg = newInstance("com.k2fsa.sherpa.onnx.OfflineTtsKokoroModelConfig")
        setProperty(kokoroCfg, "model", model.modelFile.absolutePath)
        setProperty(kokoroCfg, "tokens", model.tokensFile.absolutePath)
        model.dataDir?.let { setPropertyIfAvailable(kokoroCfg, "dataDir", it.absolutePath) }
        model.voicesFile?.let { setPropertyIfAvailable(kokoroCfg, "voices", it.absolutePath) }
        model.lexiconFile?.let { setPropertyIfAvailable(kokoroCfg, "lexicon", it.absolutePath) }

        val modelCfg = newInstance("com.k2fsa.sherpa.onnx.OfflineTtsModelConfig")
        setProperty(modelCfg, "vits", vitsCfg)
        setProperty(modelCfg, "kokoro", kokoroCfg)
        setPropertyIfAvailable(modelCfg, "numThreads", 2)
        setPropertyIfAvailable(modelCfg, "provider", "cpu")
        setPropertyIfAvailable(modelCfg, "debug", false)

        val config = newInstance("com.k2fsa.sherpa.onnx.OfflineTtsConfig")
        setProperty(config, "model", modelCfg)
        setPropertyIfAvailable(config, "maxNumSentences", 1)
        setPropertyIfAvailable(config, "silenceScale", 0.2f)

        val ttsClass = Class.forName("com.k2fsa.sherpa.onnx.OfflineTts")
        val constructors = ttsClass.declaredConstructors
        val twoArg = constructors.firstOrNull { ctor ->
            ctor.parameterCount == 2 && ctor.parameterTypes[1].isAssignableFrom(config.javaClass)
        }
        val oneArg = constructors.firstOrNull { ctor ->
            ctor.parameterCount == 1 && ctor.parameterTypes[0].isAssignableFrom(config.javaClass)
        }
        val ctor = twoArg ?: oneArg
            ?: throw IllegalStateException("No compatible OfflineTts constructor")
        ctor.isAccessible = true
        return if (ctor.parameterCount == 2) {
            ctor.newInstance(appContext.assets, config)
        } else {
            ctor.newInstance(config)
        }
    }

    private fun generateSherpaAudio(engine: Any, text: String): Pair<FloatArray, Int> {
        val methods = engine.javaClass.methods.filter {
            it.name == "generate" && it.parameterCount >= 1
        }
        val method = methods.firstOrNull { it.parameterCount == 3 }
            ?: methods.firstOrNull { it.parameterCount == 2 }
            ?: methods.firstOrNull { it.parameterCount == 1 }
            ?: throw IllegalStateException("OfflineTts.generate not found")
        method.isAccessible = true
        val audio = when (method.parameterCount) {
            1 -> method.invoke(engine, text)
            2 -> {
                val secondType = method.parameterTypes[1]
                val second: Any = if (secondType == Int::class.javaPrimitiveType ||
                    secondType == Int::class.javaObjectType
                ) {
                    0
                } else {
                    1.0f
                }
                method.invoke(engine, text, second)
            }
            else -> method.invoke(engine, text, 0, 1.0f)
        } ?: throw IllegalStateException("OfflineTts.generate returned null")

        val samples = audio.javaClass.methods
            .firstOrNull { it.name == "getSamples" }
            ?.invoke(audio) as? FloatArray
            ?: throw IllegalStateException("GeneratedAudio.samples missing")
        val sampleRate = audio.javaClass.methods
            .firstOrNull { it.name == "getSampleRate" }
            ?.invoke(audio) as? Int ?: 22050
        return samples to sampleRate
    }

    private fun newInstance(className: String): Any {
        val clazz = Class.forName(className)
        val ctor = clazz.declaredConstructors.firstOrNull { it.parameterCount == 0 }
            ?: throw IllegalStateException("$className has no no-arg constructor")
        ctor.isAccessible = true
        return ctor.newInstance()
    }

    private fun setProperty(target: Any, name: String, value: Any?) {
        val setterName = "set" + name.replaceFirstChar { it.uppercaseChar() }
        val setter = target.javaClass.methods.firstOrNull { method ->
            method.name == setterName && method.parameterCount == 1 &&
                (value == null || isCompatible(method.parameterTypes[0], value.javaClass))
        }
        if (setter != null) {
            setter.isAccessible = true
            setter.invoke(target, value)
            return
        }
        val field = runCatching { target.javaClass.getDeclaredField(name) }.getOrNull()
            ?: runCatching { target.javaClass.getField(name) }.getOrNull()
        if (field != null) {
            field.isAccessible = true
            field.set(target, value)
            return
        }
        throw IllegalStateException("No property '$name' on ${target.javaClass.simpleName}")
    }

    private fun setPropertyIfAvailable(target: Any, name: String, value: Any?) {
        runCatching { setProperty(target, name, value) }
    }

    private fun isCompatible(param: Class<*>, arg: Class<*>): Boolean =
        param.isAssignableFrom(arg) ||
            ((param.isPrimitive || arg.isPrimitive) && boxed(param) == boxed(arg))

    private fun boxed(clazz: Class<*>): Class<*> = when (clazz) {
        Int::class.javaPrimitiveType -> Int::class.javaObjectType
        Float::class.javaPrimitiveType -> Float::class.javaObjectType
        Boolean::class.javaPrimitiveType -> Boolean::class.javaObjectType
        else -> clazz
    }

    // ---- Audio focus (ducking) and shared helpers ----

    private fun requestAudioFocus(): Boolean {
        synchronized(focusLock) {
            if (focusRequest != null) return true
            val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                .setAudioAttributes(speechAttributes)
                .setAcceptsDelayedFocusGain(false)
                .setOnAudioFocusChangeListener { }
                .build()
            val result = audioManager.requestAudioFocus(request)
            return if (result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
                focusRequest = request
                log.add("TTS", "Audio focus granted (AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)")
                true
            } else {
                log.add("TTS", "Audio focus request not granted (result=$result)")
                false
            }
        }
    }

    private fun abandonAudioFocus() {
        val request = synchronized(focusLock) {
            val current = focusRequest
            focusRequest = null
            current
        }
        if (request != null) {
            runCatching { audioManager.abandonAudioFocusRequest(request) }
            log.add("TTS", "Audio focus released")
        }
    }

    private fun stopInternal() {
        speakGeneration++
        speechJob?.cancel()
        speechJob = null
        stopAudioTrack()
        androidTts?.stop()
        pendingAndroidText = null
        setSpeaking(false)
        abandonAudioFocus()
    }

    private fun stopAudioTrack() {
        val track = synchronized(trackLock) {
            val current = audioTrack
            audioTrack = null
            current
        }
        if (track != null) {
            runCatching { track.pause() }
            runCatching { track.flush() }
            runCatching { track.stop() }
            runCatching { track.release() }
        }
    }

    private fun setSpeaking(value: Boolean) {
        _status.update { if (it.speaking == value) it else it.copy(speaking = value) }
    }
}
