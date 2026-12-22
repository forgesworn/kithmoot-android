package dev.forgesworn.kithmoot.media

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext
import java.net.URI
import java.util.concurrent.ConcurrentHashMap

/**
 * Strictly opt-in offline on-device speech and translation controller (G1, G10, G31, G32).
 *
 * Never contacts any remote/cloud API. On Android, dictation/transcription uses
 * only `SpeechRecognizer.createOnDeviceSpeechRecognizer` (checked via
 * `isOnDeviceRecognitionAvailable`) or an explicit loopback-only local engine
 * (`127.0.0.1`, `[::1]`, `localhost`). Derived transcripts and translations
 * inherit the source message's disappearing expiry and are purged immediately
 * on expiry, retraction, or call entry.
 */
fun isLoopbackSpeechUrl(rawUrl: String): Boolean {
    val uri = runCatching { URI(rawUrl.trim()) }.getOrNull() ?: return false
    val scheme = uri.scheme?.lowercase() ?: return false
    if (scheme != "http" && scheme != "https") return false
    if (uri.userInfo != null) return false
    val host = uri.host?.lowercase() ?: return false
    return host == "127.0.0.1" || host == "localhost" || host == "::1" || host == "[::1]"
}

data class OfflineSpeechPreferences(
    val enabled: Boolean = false,
    val localEndpoint: String? = null,
    val preferredLanguage: String = "en",
) {
    fun validatedEndpoint(): String? = localEndpoint?.takeIf(::isLoopbackSpeechUrl)
}

interface LocalSpeechBackend {
    val name: String
    val supportedLanguages: Set<String>
    suspend fun transcribe(audioBytes: ByteArray, mimeType: String, language: String?): String?
    suspend fun dictate(language: String?): String?
    suspend fun translate(text: String, targetLanguage: String): String?
}

sealed interface SpeechResult {
    data class Ok(val text: String, val language: String, val engineName: String) : SpeechResult
    data class Unavailable(val reason: String) : SpeechResult
    data object Cancelled : SpeechResult
}

data class DerivedTextEntry(
    val messageId: String,
    val kind: String, // "transcript" | "translation"
    val text: String,
    val language: String,
    val expiresAt: Long?,
)

class OfflineSpeechController(
    private val backendProvider: () -> LocalSpeechBackend? = { null },
    private val nowSeconds: () -> Long = { System.currentTimeMillis() / 1000L },
) {
    @Volatile
    private var prefs = OfflineSpeechPreferences()
    private val derived = ConcurrentHashMap<String, DerivedTextEntry>()
    private val activeJobs = ConcurrentHashMap.newKeySet<Job>()

    fun preferences(): OfflineSpeechPreferences = prefs

    fun configure(next: OfflineSpeechPreferences) {
        if (next.localEndpoint != null && !isLoopbackSpeechUrl(next.localEndpoint)) {
            throw IllegalArgumentException("Offline speech only allows on-device or loopback endpoints (127.0.0.1, ::1, localhost). Cloud endpoints are refused.")
        }
        prefs = next
        if (!next.enabled) {
            cancelAll()
            derived.clear()
        }
    }

    suspend fun transcribeVoiceNote(
        messageId: String,
        audioBytes: ByteArray,
        mimeType: String,
        expiresAt: Long? = null,
        language: String? = null,
    ): SpeechResult {
        if (!prefs.enabled) return SpeechResult.Unavailable("Offline transcription is turned off in Settings.")
        val now = nowSeconds()
        if (expiresAt != null && expiresAt <= now) {
            purgeForMessage(messageId)
            return SpeechResult.Unavailable("This voice note has expired.")
        }
        val backend = backendProvider()
            ?: return SpeechResult.Unavailable("No on-device speech model is installed. Audio stays on this device and will not be sent to a cloud service.")
        val lang = (language ?: prefs.preferredLanguage).lowercase()
        if (backend.supportedLanguages.isNotEmpty() && lang !in backend.supportedLanguages) {
            return SpeechResult.Unavailable("On-device transcription is unavailable for language '$lang' on this device.")
        }
        val child = SupervisorJob(currentCoroutineContext()[Job])
        activeJobs.add(child)
        return try {
            val text = withContext(child) { backend.transcribe(audioBytes, mimeType, lang)?.trim() }
                ?: return SpeechResult.Unavailable("No speech was recognised locally.")
            if (expiresAt != null && expiresAt <= nowSeconds()) {
                purgeForMessage(messageId)
                return SpeechResult.Unavailable("This voice note has expired.")
            }
            derived["transcript:$messageId"] = DerivedTextEntry(messageId, "transcript", text, lang, expiresAt)
            SpeechResult.Ok(text, lang, backend.name)
        } catch (_: CancellationException) {
            SpeechResult.Cancelled
        } finally {
            activeJobs.remove(child)
            child.complete()
        }
    }

    /** Dictation ALWAYS returns text for composer draft review before Send — never sends directly. */
    suspend fun dictateDraft(language: String? = null): SpeechResult {
        if (!prefs.enabled) return SpeechResult.Unavailable("Offline dictation is turned off in Settings.")
        val backend = backendProvider()
            ?: return SpeechResult.Unavailable("On-device dictation is unavailable on this device. Nothing is sent to a cloud service.")
        val lang = (language ?: prefs.preferredLanguage).lowercase()
        if (backend.supportedLanguages.isNotEmpty() && lang !in backend.supportedLanguages) {
            return SpeechResult.Unavailable("On-device dictation is unavailable for language '$lang' on this device.")
        }
        val child = SupervisorJob(currentCoroutineContext()[Job])
        activeJobs.add(child)
        return try {
            val text = withContext(child) { backend.dictate(lang)?.trim() }
                ?: return SpeechResult.Unavailable("No dictation captured.")
            SpeechResult.Ok(text, lang, backend.name)
        } catch (_: CancellationException) {
            SpeechResult.Cancelled
        } finally {
            activeJobs.remove(child)
            child.complete()
        }
    }

    suspend fun translateMessage(
        messageId: String,
        originalText: String,
        targetLanguage: String,
        expiresAt: Long? = null,
    ): SpeechResult {
        if (!prefs.enabled) return SpeechResult.Unavailable("Offline translation is turned off in Settings.")
        val now = nowSeconds()
        if (expiresAt != null && expiresAt <= now) {
            purgeForMessage(messageId)
            return SpeechResult.Unavailable("This message has expired.")
        }
        val backend = backendProvider()
            ?: return SpeechResult.Unavailable("No offline translation model is installed. Text will not be sent to a remote translation service.")
        val lang = targetLanguage.lowercase()
        if (backend.supportedLanguages.isNotEmpty() && lang !in backend.supportedLanguages) {
            return SpeechResult.Unavailable("Offline translation to '$lang' is unavailable on this device.")
        }
        val child = SupervisorJob(currentCoroutineContext()[Job])
        activeJobs.add(child)
        return try {
            val translated = withContext(child) { backend.translate(originalText, lang)?.trim() }
                ?: return SpeechResult.Unavailable("Translation returned no text.")
            if (expiresAt != null && expiresAt <= nowSeconds()) {
                purgeForMessage(messageId)
                return SpeechResult.Unavailable("This message has expired.")
            }
            derived["translation:$messageId:$lang"] = DerivedTextEntry(messageId, "translation", translated, lang, expiresAt)
            SpeechResult.Ok(translated, lang, backend.name)
        } catch (_: CancellationException) {
            SpeechResult.Cancelled
        } finally {
            activeJobs.remove(child)
            child.complete()
        }
    }

    fun getTranscript(messageId: String): DerivedTextEntry? {
        purgeExpired()
        return derived["transcript:$messageId"]
    }

    fun getTranslation(messageId: String, targetLanguage: String): DerivedTextEntry? {
        purgeExpired()
        return derived["translation:$messageId:${targetLanguage.lowercase()}"]
    }

    /** Immediately stop active dictation, transcription or translation on call entry or room leave. */
    fun cancelForCall() = cancelAll()

    fun cancelAll() {
        for (job in activeJobs.toList()) {
            job.cancel(CancellationException("Stopped for call or navigation"))
            activeJobs.remove(job)
        }
    }

    /** G32 inheritance: delete derived transcripts/translations when a message expires or is retracted. */
    fun purgeForMessage(messageId: String): Int {
        var removed = 0
        for ((k, v) in derived.entries.toList()) {
            if (v.messageId == messageId && derived.remove(k) != null) removed++
        }
        return removed
    }

    fun purgeExpired(now: Long = nowSeconds()): Int {
        var removed = 0
        for ((k, v) in derived.entries.toList()) {
            if (v.expiresAt != null && v.expiresAt <= now && derived.remove(k) != null) removed++
        }
        return removed
    }
}
