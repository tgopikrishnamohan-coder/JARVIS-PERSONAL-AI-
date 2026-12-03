package com.personal.jarvis.service

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.core.app.NotificationCompat
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import org.vosk.android.RecognitionListener as VoskListener
import org.vosk.android.SpeechService
import org.vosk.android.StorageService
import java.util.Locale

class JarvisVoiceService : Service(), TextToSpeech.OnInitListener {

    companion object {
        @Volatile
        var isRunning: Boolean = false
        private const val CHANNEL_ID = "jarvis_voice_channel"
        private const val NOTIFICATION_ID = 101
    }

    private enum class State { WAKE_WORD, COMMAND, CONFIRM_WHATSAPP }

    private var state = State.WAKE_WORD
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var voskModel: Model? = null
    private var voskService: SpeechService? = null
    private var androidRecognizer: SpeechRecognizer? = null
    private lateinit var callHelper: CallControlHelper
    private val mainHandler = Handler(Looper.getMainLooper())

    private var pendingContactName: String? = null
    private var pendingPhone: String? = null
    private var pendingMessage: String? = null

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        callHelper = CallControlHelper(this)
        tts = TextToSpeech(this, this)
        startAsForeground()
        initVoskWakeWord()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        return START_STICKY
    }

    private fun startAsForeground() {
        val nm = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            nm.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    "Jarvis Assistant",
                    NotificationManager.IMPORTANCE_LOW
                )
            )
        }

        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Jarvis is listening")
            .setContentText("Say \"Hey Jarvis\" from any app")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setOngoing(true)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            val res = tts?.setLanguage(Locale("en", "IN"))
            ttsReady = res != TextToSpeech.LANG_MISSING_DATA && res != TextToSpeech.LANG_NOT_SUPPORTED
            if (!ttsReady) {
                tts?.language = Locale.US
                ttsReady = true
            }
        }
    }

    private fun initVoskWakeWord() {
        StorageService.unpack(
            this,
            "model-en",
            "model",
            { model ->
                voskModel = model
                if (isRunning) {
                    mainHandler.post { startWakeWordListening() }
                }
            },
            { e -> e.printStackTrace() }
        )
    }

    private fun releaseVoskMic() {
        try {
            voskService?.stop()
            voskService?.shutdown()
        } catch (_: Exception) {
        } finally {
            voskService = null
        }
    }

    private fun startWakeWordListening() {
        if (!isRunning) return
        val model = voskModel ?: return
        state = State.WAKE_WORD
        releaseVoskMic()

        try {
            val recognizer = Recognizer(model, 16000.0f)
            voskService = SpeechService(recognizer, 16000.0f).apply {
                startListening(object : VoskListener {
                    override fun onPartialResult(hypothesis: String?) {
                        checkWakeWord(hypothesis)
                    }

                    override fun onResult(hypothesis: String?) {
                        checkWakeWord(hypothesis)
                    }

                    override fun onFinalResult(hypothesis: String?) {}
                    override fun onError(exception: Exception?) {}
                    override fun onTimeout() {}
                })
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    private fun checkWakeWord(jsonStr: String?) {
        if (state != State.WAKE_WORD || jsonStr.isNullOrBlank()) return
        val spoken = runCatching {
            val obj = JSONObject(jsonStr)
            (obj.optString("partial") + " " + obj.optString("text")).lowercase()
        }.getOrDefault("")

        if (spoken.contains("hey jarvis") || spoken.contains("jarvis")) {
            state = State.COMMAND
            mainHandler.post {
                releaseVoskMic()
                speakAndThen("Yes?") { startCommandListening() }
            }
        }
    }

    private fun startCommandListening() {
        if (!isRunning) return
        if (SpeechRecognizer.isRecognitionAvailable(this)) {
            listenWithAndroidRecognizer()
        } else {
            listenWithVoskFallback()
        }
    }

    private fun listenWithAndroidRecognizer() {
        mainHandler.post {
            releaseVoskMic()
            androidRecognizer?.destroy()
            androidRecognizer = SpeechRecognizer.createSpeechRecognizer(this).apply {
                setRecognitionListener(object : RecognitionListener {
                    override fun onResults(results: Bundle?) {
                        val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        val spoken = matches?.firstOrNull()?.lowercase()?.trim().orEmpty()
                        handleSpokenInput(spoken)
                    }

                    override fun onError(error: Int) {
                        if (state == State.CONFIRM_WHATSAPP) {
                            speakAndThen("Didn't hear confirmation. Please say send it or cancel.") {
                                startCommandListening()
                            }
                        } else {
                            speakAndThen("Didn't catch that.") { startWakeWordListening() }
                        }
                    }

                    override fun onReadyForSpeech(params: Bundle?) {}
                    override fun onBeginningOfSpeech() {}
                    override fun onRmsChanged(rmsdB: Float) {}
                    override fun onBufferReceived(buffer: ByteArray?) {}
                    override fun onEndOfSpeech() {}
                    override fun onPartialResults(partialResults: Bundle?) {}
                    override fun onEvent(eventType: Int, params: Bundle?) {}
                })
            }

            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(
                    RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                    RecognizerIntent.LANGUAGE_MODEL_FREE_FORM
                )
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-IN")
            }
            androidRecognizer?.startListening(intent)
        }
    }

    private fun listenWithVoskFallback() {
        val model = voskModel ?: run {
            startWakeWordListening()
            return
        }
        releaseVoskMic()
        var handled = false

        val timeoutTask = Runnable {
            if (!handled) {
                handled = true
                releaseVoskMic()
                speakAndThen("Didn't catch that.") { startWakeWordListening() }
            }
        }
        mainHandler.postDelayed(timeoutTask, 7000L)

        try {
            val recognizer = Recognizer(model, 16000.0f)
            voskService = SpeechService(recognizer, 16000.0f).apply {
                startListening(object : VoskListener {
                    override fun onPartialResult(hypothesis: String?) {}
                    override fun onResult(hypothesis: String?) {
                        val text = runCatching {
                            JSONObject(hypothesis.orEmpty()).optString("text")
                        }.getOrDefault("").lowercase().trim()
                        if (text.isNotEmpty() && !handled) {
                            handled = true
                            mainHandler.removeCallbacks(timeoutTask)
                            mainHandler.post {
                                releaseVoskMic()
                                handleSpokenInput(text)
                            }
                        }
                    }

                    override fun onFinalResult(hypothesis: String?) {}
                    override fun onError(exception: Exception?) {
                        if (!handled) {
                            handled = true
                            mainHandler.removeCallbacks(timeoutTask)
                            mainHandler.post {
                                releaseVoskMic()
                                startWakeWordListening()
                            }
                        }
                    }

                    override fun onTimeout() {}
                })
            }
        } catch (e: Exception) {
            mainHandler.removeCallbacks(timeoutTask)
            startWakeWordListening()
        }
    }

    private fun handleSpokenInput(text: String) {
        if (text.isBlank()) {
            speakAndThen("Didn't catch that.") { startWakeWordListening() }
            return
        }

        if (state == State.CONFIRM_WHATSAPP) {
            handleWhatsAppConfirmation(text)
            return
        }

        when {
            text.contains("answer") || text.contains("pick up") -> {
                val ok = callHelper.answerCall(audioOnly = true)
                val reply = if (ok) "Answering call." else "No ringing call found."
                speakAndThen(reply) { startWakeWordListening() }
            }

            text.contains("hang up") || text.contains("end call") ||
                text.contains("cut the call") || text.contains("reject") -> {
                val ok = callHelper.hangUpCall()
                val reply = if (ok) "Call ended." else "Could not end call."
                speakAndThen(reply) { startWakeWordListening() }
            }

            text.contains("call the police") || text.contains("call police") -> {
                speakAndThen("Calling police emergency services.") {
                    callHelper.callPolice()
                    startWakeWordListening()
                }
            }

            text.contains("whatsapp") || text.contains("message") -> {
                parseAndConfirmWhatsApp(text)
            }

            text.startsWith("call ") -> {
                val name = text.removePrefix("call ").trim()
                val statusMsg = callHelper.callContactByName(name)
                speakAndThen(statusMsg) { startWakeWordListening() }
            }

            else -> {
                speakAndThen("Sorry, I didn't understand that command.") {
                    startWakeWordListening()
                }
            }
        }
    }

    private fun parseAndConfirmWhatsApp(text: String) {
        val cleaned = text
            .removePrefix("send a ")
            .removePrefix("send ")
            .trim()

        val regex = Regex("""(?:whatsapp|message)\s+(?:to\s+)?(.+?)\s+(?:saying|that|say)\s+(.+)""")
        val match = regex.find(cleaned)
        if (match == null) {
            speakAndThen("Please say, WhatsApp contact name, saying, your message.") {
                startWakeWordListening()
            }
            return
        }

        val spokenName = match.groupValues[1].trim()
        val msgBody = match.groupValues[2].trim()
        val contact = callHelper.findContact(spokenName)

        if (contact == null) {
            speakAndThen("I couldn't find $spokenName in your contacts.") {
                startWakeWordListening()
            }
            return
        }

        pendingContactName = contact.name
        pendingPhone = contact.phoneNumber
        pendingMessage = msgBody
        state = State.CONFIRM_WHATSAPP

        speakAndThen("Message for ${contact.name}: $msgBody. Say send, send it, or send it jarvis to confirm, or cancel.") {
            startCommandListening()
        }
    }

    private fun handleWhatsAppConfirmation(text: String) {
        when {
            text == "send" || text.contains("send it") || text.contains("send it jarvis") -> {
                val phone = pendingPhone
                val msg = pendingMessage
                clearPending()
                if (phone != null && msg != null) {
                    speakAndThen("Sending WhatsApp message.") {
                        JarvisAccessibilityService.sendWhatsAppMessage(this, phone, msg)
                        startWakeWordListening()
                    }
                } else {
                    startWakeWordListening()
                }
            }

            text.contains("cancel") || text.contains("no") || text.contains("stop") -> {
                clearPending()
                speakAndThen("Message cancelled.") { startWakeWordListening() }
            }

            else -> {
                speakAndThen("Please say send, send it jarvis, or cancel.") {
                    startCommandListening()
                }
            }
        }
    }

    private fun clearPending() {
        pendingContactName = null
        pendingPhone = null
        pendingMessage = null
        state = State.WAKE_WORD
    }

    private fun speakAndThen(message: String, onDone: () -> Unit) {
        val engine = tts
        if (engine == null || !ttsReady) {
            mainHandler.post { onDone() }
            return
        }

        val uttId = "jarvis_${System.currentTimeMillis()}"
        engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {}
            override fun onDone(utteranceId: String?) {
                if (utteranceId == uttId) mainHandler.post { onDone() }
            }

            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) {
                if (utteranceId == uttId) mainHandler.post { onDone() }
            }
        })

        val result = engine.speak(message, TextToSpeech.QUEUE_FLUSH, null, uttId)
        if (result == TextToSpeech.ERROR) {
            mainHandler.post { onDone() }
        }
    }

    override fun onDestroy() {
        isRunning = false
        mainHandler.removeCallbacksAndMessages(null)
        releaseVoskMic()
        androidRecognizer?.destroy()
        tts?.shutdown()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
