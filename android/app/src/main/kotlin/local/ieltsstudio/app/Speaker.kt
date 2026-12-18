package local.ieltsstudio.app

import android.content.Context
import android.content.Intent
import android.speech.tts.TextToSpeech
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.util.Locale

/**
 * System text-to-speech, preferring a British voice like the Mac app's `Speaker`.
 * Many phones sold in China ship without an English voice, so the state is shown in Settings.
 */
class Speaker(context: Context) : TextToSpeech.OnInitListener {
    enum class Voice(val label: String) {
        Loading("正在准备语音…"),
        British("英音（en-GB）"),
        American("美音（未找到英音）"),
        English("英语（未找到英音）"),
        Missing("没有可用的英语语音"),
    }

    var voice: Voice by mutableStateOf(Voice.Loading)
        private set

    private val tts = TextToSpeech(context.applicationContext, this)

    override fun onInit(status: Int) {
        if (status != TextToSpeech.SUCCESS) {
            voice = Voice.Missing
            return
        }
        // LANG_AVAILABLE alone means English without that country's accent, so require the country for UK and US.
        val country = TextToSpeech.LANG_COUNTRY_AVAILABLE
        voice = listOf(
            Triple(Locale.UK, country, Voice.British),
            Triple(Locale.US, country, Voice.American),
            Triple(Locale.ENGLISH, TextToSpeech.LANG_AVAILABLE, Voice.English),
        ).firstOrNull { (locale, needed, _) -> tts.setLanguage(locale) >= needed }?.third ?: Voice.Missing
    }

    val ready: Boolean get() = voice != Voice.Loading && voice != Voice.Missing

    /** [rate] 1.0 is the engine's normal speed. The Mac app uses a slightly slow 0.45 of AVSpeech's range. */
    fun say(text: String, rate: Float = 0.9f) {
        if (!ready || text.isBlank()) return
        tts.stop()
        tts.setSpeechRate(rate)
        tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, "say")
    }

    fun stop() {
        if (ready) tts.stop()
    }

    companion object {
        /** Opens the system text-to-speech settings, where a voice engine or data can be installed. */
        fun settingsIntent() = Intent("com.android.settings.TTS_SETTINGS").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
}
