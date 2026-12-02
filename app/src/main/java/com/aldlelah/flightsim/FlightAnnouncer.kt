package com.aldlelah.flightsim

import android.content.Context
import android.speech.tts.TextToSpeech
import android.speech.tts.Voice
import java.util.Locale

/**
 * A simple Arabic (فصحى) text-to-speech "flight attendant" voice for autopilot departure /
 * in-flight / arrival announcements. There is no bundled audio here — this relies entirely on
 * whatever Arabic text-to-speech voice data the device's own TTS engine already has installed,
 * so it's best-effort: on a device with no Arabic voice installed, [isReady] simply stays false
 * and callers should skip announcing instead of erroring.
 */
class FlightAnnouncer(context: Context) {
    private var tts: TextToSpeech? = null
    var isReady: Boolean = false
        private set

    // بطلب سليم: كان إعلان الانطلاق أحياناً لا يصدر أي صوت أبداً عند أول رحلة طيار آلي في
    // الجلسة. السبب: تهيئة محرك TextToSpeech غير متزامنة (تستغرق عشرات/مئات المللي ثانية)،
    // وكان speak() يُستدعى فوراً مع announce() قبل اكتمالها، فتُرفض الجملة بصمت لأن isReady
    // لا تزال false في تلك اللحظة. الحل: أي نص يصل قبل الجاهزية يُحفظ هنا مؤقتاً، ثم يُنطق
    // بمجرد اكتمال التهيئة، بدل ضياعه نهائياً.
    private val pendingUtterances = mutableListOf<String>()

    init {
        val engine = TextToSpeech(context.applicationContext) { status ->
            if (status == TextToSpeech.SUCCESS) {
                val ready = tts
                if (ready != null) {
                    val result = ready.setLanguage(Locale("ar"))
                    isReady = result != TextToSpeech.LANG_MISSING_DATA &&
                        result != TextToSpeech.LANG_NOT_SUPPORTED
                    if (isReady) {
                        selectFemaleVoiceIfAvailable(ready)
                        if (pendingUtterances.isNotEmpty()) {
                            val queued = pendingUtterances.toList()
                            pendingUtterances.clear()
                            queued.forEach { speak(it) }
                        }
                    }
                }
            }
        }
        tts = engine
    }

    /** Best-effort only — not every engine exposes gender info, and some Arabic voice packs are
     *  male-only, so this silently keeps whatever voice setLanguage() already picked if no
     *  explicitly "female" voice is found. */
    private fun selectFemaleVoiceIfAvailable(engine: TextToSpeech) {
        try {
            val voices: Set<Voice>? = engine.voices
            val arabicFemale = voices?.firstOrNull { voice ->
                voice.locale.language == "ar" &&
                    voice.name.lowercase(Locale.ROOT).contains("female")
            }
            if (arabicFemale != null) engine.voice = arabicFemale
        } catch (_: Exception) {
            // Keep the engine's own default Arabic voice.
        }
    }

    /** Queues [text] to be spoken after anything already queued (QUEUE_ADD), so overlapping
     *  announcements don't cut each other off. No-op if TTS never finished initializing. */
    fun speak(text: String) {
        val engine = tts ?: return
        if (!isReady) {
            // لم يكتمل تهيئة المحرك بعد — نحفظ النص لنطقه عند اكتمالها بدل إضاعته.
            pendingUtterances.add(text)
            return
        }
        try {
            engine.speak(text, TextToSpeech.QUEUE_ADD, null, "dalilah_${System.nanoTime()}")
        } catch (_: Exception) {
        }
    }

    /** Clears anything queued/speaking right now — used when the user turns the voice off or
     *  cancels the flight, so it doesn't keep talking afterwards. */
    fun stopSpeaking() {
        pendingUtterances.clear()
        try { tts?.stop() } catch (_: Exception) {
        }
    }

    fun release() {
        pendingUtterances.clear()
        try {
            tts?.stop()
            tts?.shutdown()
        } catch (_: Exception) {
        }
        tts = null
        isReady = false
    }
}
