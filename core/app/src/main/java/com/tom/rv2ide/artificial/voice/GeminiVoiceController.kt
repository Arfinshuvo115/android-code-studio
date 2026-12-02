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
                    if (languageTag == "bn-BD" &&
                        (error == SpeechRecognizer.ERROR_NO_MATCH ||
                         error == SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED)) {
                        onStatus("বাংলা শনাক্ত হয়নি—English voice command চেষ্টা করছি…")
                        startListening("en-US")
                        return
                    }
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
            val wavBytes = withContext(Dispatchers.IO) {
                val request = JSONObject().apply {
                    put("model", "gemini-3.8-flash-tts")
                    put("input", JSONArray().put(JSONObject().apply {
                        put("type", "user_input")
                        put("content", JSONArray().put(JSONObject().apply {
                            put("type", "text")
                            put("text", text)
                            put("annotations", JSONArray().put(JSONObject().apply {
                                put("type", "speech_metadata")
                                put("style", if (languageCode.startsWith("bn")) {
                                    "Warm, clear, natural Bengali pronunciation with a friendly female-presenting delivery."
                                } else {
                                    "Warm, clear, natural English pronunciation with a friendly female-presenting delivery."
                                })
                            }))
                        }))
                    }))
                    put("response_format", JSONObject().apply {
                        put("type", "audio")
                        put("mime_type", "audio/wav")
                        put("sample_rate", 24000)
                    })
                    put("generation_config", JSONObject().put("speech_config",
                        JSONArray().put(JSONObject().put("voice", voiceName))))
                }
                val connection = (URL("https://generativelanguage.googleapis.com/v1beta/interactions")
                    .openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 20000
                    readTimeout = 90000
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json; charset=utf-8")
                    setRequestProperty("x-goog-api-key", apiKey)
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
                    val root = JSONObject(body)
                    val steps = root.optJSONArray("steps")
                        ?: throw IllegalStateException("Gemini TTS response-এ audio steps নেই।")
                    var encoded: String? = null
                    for (stepIndex in 0 until steps.length()) {
                        val content = steps.optJSONObject(stepIndex)?.optJSONArray("content") ?: continue
                        for (partIndex in 0 until content.length()) {
                            val part = content.optJSONObject(partIndex) ?: continue
                            if (part.optString("type") == "audio") {
                                encoded = part.optString("data").takeIf { it.isNotBlank() }
                                if (encoded != null) break
                            }
                        }
                        if (encoded != null) break
                    }
                    Base64.decode(encoded ?: throw IllegalStateException("Gemini TTS কোনো audio data ফেরত দেয়নি।"), Base64.DEFAULT)
                } finally {
                    connection.disconnect()
                }
            }
            playWav(wavBytes)
        } catch (error: Exception) {
            withContext(Dispatchers.Main) { onError("Gemini TTS: ${error.message ?: "অজানা সমস্যা"}") }
        }
    }

    private suspend fun playWav(wav: ByteArray) = withContext(Dispatchers.IO) {
        if (wav.size < 44 || String(wav, 0, 4, Charsets.US_ASCII) != "RIFF" ||
            String(wav, 8, 4, Charsets.US_ASCII) != "WAVE") {
            throw IllegalStateException("Gemini TTS invalid WAV audio পাঠিয়েছে।")
        }
        fun readInt(offset: Int): Int =
            (wav[offset].toInt() and 0xff) or
            ((wav[offset + 1].toInt() and 0xff) shl 8) or
            ((wav[offset + 2].toInt() and 0xff) shl 16) or
            ((wav[offset + 3].toInt() and 0xff) shl 24)
        fun readShort(offset: Int): Int =
            (wav[offset].toInt() and 0xff) or ((wav[offset + 1].toInt() and 0xff) shl 8)

        var offset = 12
        var dataOffset = -1
        var dataLength = 0
        var sampleRate = 24000
        var channels = 1
        var bitsPerSample = 16
        while (offset + 8 <= wav.size) {
            val chunkId = String(wav, offset, 4, Charsets.US_ASCII)
            val chunkSize = readInt(offset + 4).coerceAtLeast(0)
            val payload = offset + 8
            if (payload + chunkSize > wav.size) break
            when (chunkId) {
                "fmt " -> if (chunkSize >= 16) {
                    channels = readShort(payload + 2)
                    sampleRate = readInt(payload + 4)
                    bitsPerSample = readShort(payload + 14)
                }
                "data" -> {
                    dataOffset = payload
                    dataLength = chunkSize
                    break
                }
            }
            offset = payload + chunkSize + (chunkSize % 2)
        }
        if (dataOffset < 0 || dataLength <= 0) throw IllegalStateException("WAV-এ audio data chunk নেই।")
        if (bitsPerSample != 16 || channels !in 1..2 || sampleRate !in 8000..48000) {
            throw IllegalStateException("অসমর্থিত TTS audio format: ${sampleRate}Hz, ${channels} channel, ${bitsPerSample}-bit")
        }
        val channelMask = if (channels == 1) AudioFormat.CHANNEL_OUT_MONO else AudioFormat.CHANNEL_OUT_STEREO
        val minBuffer = AudioTrack.getMinBufferSize(sampleRate, channelMask, AudioFormat.ENCODING_PCM_16BIT)
        val track = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build())
            .setAudioFormat(AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(sampleRate)
                .setChannelMask(channelMask)
                .build())
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setBufferSizeInBytes(maxOf(minBuffer, 8192))
            .build()
        audioTrack = track
        try {
            track.play()
            var writtenTotal = 0
            while (writtenTotal < dataLength) {
                val count = minOf(8192, dataLength - writtenTotal)
                val written = track.write(wav, dataOffset + writtenTotal, count)
                if (written < 0) throw IllegalStateException("Audio playback write failed: $written")
                if (written == 0) {
                    delay(10)
                } else {
                    writtenTotal += written
                }
            }
            val expectedFrames = dataLength / (channels * 2)
            while (track.playbackHeadPosition.toLong() < expectedFrames.toLong() &&
                track.playState == AudioTrack.PLAYSTATE_PLAYING) {
                delay(30)
            }
        } finally {
            try { track.stop() } catch (_: Exception) { }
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
