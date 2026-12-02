/*
 * Android Code Studio voice assistant.
 * Uses Android SpeechRecognizer for input and Gemini TTS for spoken output.
 */
package com.tom.rv2ide.artificial.voice

import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Base64
import com.tom.rv2ide.artificial.secrets.ApiKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

class GeminiVoiceController(
    context: Context,
    private val onTranscript: (String) -> Unit,
    private val onStatus: (String) -> Unit,
    private val onError: (String) -> Unit
) {
    private val appContext = context.applicationContext
    private var recognizer: SpeechRecognizer? = null
    private var audioTrack: AudioTrack? = null

    fun startListening(languageTag: String = "bn-BD") {
        if (!SpeechRecognizer.isRecognitionAvailable(appContext)) {
            onError("এই ডিভাইসে speech recognition উপলভ্য নয়।")
            return
        }
        stopListening()
        recognizer = SpeechRecognizer.createSpeechRecognizer(appContext).also { speech ->
            speech.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {
                    onStatus("শুনছি… এখন নির্দেশ দিন।")
                }
                override fun onBeginningOfSpeech() { onStatus("কথা শনাক্ত করছি…") }
                override fun onRmsChanged(rmsdB: Float) = Unit
                override fun onBufferReceived(buffer: ByteArray?) = Unit
                override fun onEndOfSpeech() { onStatus("আপনার নির্দেশ প্রক্রিয়া করছি…") }
                override fun onError(error: Int) {
                    onError(when (error) {
                        SpeechRecognizer.ERROR_AUDIO -> "মাইক্রোফোনে সমস্যা হয়েছে।"
                        SpeechRecognizer.ERROR_CLIENT -> "Speech recognizer বন্ধ হয়েছে। আবার চেষ্টা করুন।"
                        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "মাইক্রোফোন permission দেওয়া নেই।"
                        SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "Speech recognition-এর নেটওয়ার্ক সমস্যা।"
                        SpeechRecognizer.ERROR_NO_MATCH -> "কথা বোঝা যায়নি। আবার বলুন।"
                        SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "মাইক্রোফোন ব্যস্ত। একটু পরে চেষ্টা করুন।"
                        SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "কোনো কথা শোনা যায়নি।"
                        else -> "Voice recognition error: $error"
                    })
                }
                override fun onResults(results: Bundle?) {
                    val phrase = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.firstOrNull()?.trim().orEmpty()
                    if (phrase.isBlank()) onError("কোনো নির্দেশ শনাক্ত হয়নি।")
                    else onTranscript(phrase)
                }
                override fun onPartialResults(partialResults: Bundle?) = Unit
                override fun onEvent(eventType: Int, params: Bundle?) = Unit
            })
        }
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, languageTag)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, languageTag)
            putExtra(RecognizerIntent.EXTRA_ONLY_RETURN_LANGUAGE_PREFERENCE, false)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
        }
        recognizer?.startListening(intent)
    }

    fun stopListening() {
        try { recognizer?.cancel() } catch (_: Exception) { }
        try { recognizer?.destroy() } catch (_: Exception) { }
        recognizer = null
    }

    suspend fun speak(text: String, languageCode: String = "bn-BD", voiceName: String = "Kore") {
        if (text.isBlank()) return
        val apiKey = ApiKey.getGeminiApiKey()
        if (apiKey.isBlank()) {
            withContext(Dispatchers.Main) { onError("Gemini API key সেট করা নেই। AI Settings-এ API key দিন।") }
            return
        }
        try {
            val pcm = withContext(Dispatchers.IO) {
                val request = JSONObject().apply {
                    put("contents", JSONArray().put(JSONObject().put("parts",
                        JSONArray().put(JSONObject().put("text", text)))))
                    put("generationConfig", JSONObject().apply {
                        put("responseModalities", JSONArray().put("AUDIO"))
                        put("speechConfig", JSONObject().apply {
                            put("languageCode", languageCode)
                            put("voiceConfig", JSONObject().put("prebuiltVoiceConfig",
                                JSONObject().put("voiceName", voiceName)))
                        })
                    })
                }
                val connection = (URL("https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash-preview-tts:generateContent?key=$apiKey")
                    .openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 20000
                    readTimeout = 60000
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json; charset=utf-8")
                }
                try {
                    connection.outputStream.use { it.write(request.toString().toByteArray(Charsets.UTF_8)) }
                    val code = connection.responseCode
                    val body = (if (code in 200..299) connection.inputStream else connection.errorStream)
                        ?.bufferedReader()?.use { it.readText() }.orEmpty()
                    if (code !in 200..299) {
                        val message = try { JSONObject(body).optJSONObject("error")?.optString("message") } catch (_: Exception) { null }
                        throw IllegalStateException(message?.takeIf { it.isNotBlank() } ?: "Gemini TTS request failed (HTTP $code)")
                    }
                    val parts = JSONObject(body).optJSONArray("candidates")
                        ?.optJSONObject(0)?.optJSONObject("content")?.optJSONArray("parts")
                        ?: throw IllegalStateException("Gemini TTS response-এ audio data নেই।")
                    var encoded: String? = null
                    for (index in 0 until parts.length()) {
                        val inline = parts.optJSONObject(index)?.optJSONObject("inlineData")
                        if (inline != null) {
                            encoded = inline.optString("data").takeIf { it.isNotBlank() }
                            if (encoded != null) break
                        }
                    }
                    Base64.decode(encoded ?: throw IllegalStateException("Gemini TTS খালি audio পাঠিয়েছে।"), Base64.DEFAULT)
                } finally {
                    connection.disconnect()
                }
            }
            playPcm(pcm)
        } catch (error: Exception) {
            withContext(Dispatchers.Main) { onError("Gemini TTS: ${error.message ?: "অজানা সমস্যা"}") }
        }
    }

    private suspend fun playPcm(pcm: ByteArray) = withContext(Dispatchers.IO) {
        if (pcm.isEmpty()) throw IllegalStateException("Audio data খালি।")
        val format = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(24000)
            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
            .build()
        val attributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
        val track = AudioTrack.Builder()
            .setAudioAttributes(attributes)
            .setAudioFormat(format)
            .setTransferMode(AudioTrack.MODE_STATIC)
            .setBufferSizeInBytes(pcm.size)
            .build()
        audioTrack = track
        try {
            val written = track.write(pcm, 0, pcm.size)
            if (written <= 0) throw IllegalStateException("Audio playback buffer তৈরি হয়নি।")
            track.play()
            val expectedFrames = written / 2
            while (track.playbackHeadPosition < expectedFrames && track.playState == AudioTrack.PLAYSTATE_PLAYING) {
                delay(30)
            }
        } finally {
            track.stop()
            track.release()
            audioTrack = null
        }
    }

    fun release() {
        stopListening()
        try { audioTrack?.stop() } catch (_: Exception) { }
        try { audioTrack?.release() } catch (_: Exception) { }
        audioTrack = null
    }
}
