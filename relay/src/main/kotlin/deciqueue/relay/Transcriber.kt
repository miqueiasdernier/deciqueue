package deciqueue.relay

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.util.UUID

/**
 * Turns a short recording into text. The relay only passes the audio
 * through: it keeps nothing, and the text goes back to the app that sent it,
 * which answers with it as it answers with typed text.
 */
fun interface Transcriber {
    /** The text spoken in [audio]; throws [IOException] when the service fails. */
    fun transcribe(audio: ByteArray, contentType: String): String
}

/**
 * A transcription service with the OpenAI audio API (`/audio/transcriptions`),
 * such as Groq's Whisper. Its key comes from the relay's environment, never
 * from the app.
 */
class OpenAiCompatibleTranscriber(
    private val url: String,
    private val key: String,
    private val model: String,
    private val language: String?,
) : Transcriber {
    override fun transcribe(audio: ByteArray, contentType: String): String {
        val boundary = "dq" + UUID.randomUUID().toString().replace("-", "")
        val body = ByteArrayOutputStream()
        fun field(name: String, value: String) {
            body.write("--$boundary\r\nContent-Disposition: form-data; name=\"$name\"\r\n\r\n$value\r\n".toByteArray())
        }
        field("model", model)
        language?.let { field("language", it) }
        field("response_format", "json")
        body.write(("--$boundary\r\nContent-Disposition: form-data; name=\"file\"; filename=\"audio.${extension(contentType)}\"\r\n" +
            "Content-Type: $contentType\r\n\r\n").toByteArray())
        body.write(audio)
        body.write("\r\n--$boundary--\r\n".toByteArray())

        val c = URI(url).toURL().openConnection() as HttpURLConnection
        try {
            c.instanceFollowRedirects = false
            c.requestMethod = "POST"; c.doOutput = true; c.connectTimeout = 10_000; c.readTimeout = 60_000
            c.setRequestProperty("Authorization", "Bearer $key")
            c.setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
            c.outputStream.use { it.write(body.toByteArray()) }
            val code = c.responseCode
            if (code !in 200..299) throw IOException("transcription service answered HTTP $code")
            val text = c.inputStream.use { it.readBytes().decodeToString() }
            return Json.parseToJsonElement(text).jsonObject["text"]?.jsonPrimitive?.content?.trim()
                ?: throw IOException("transcription service sent no text")
        } finally {
            c.disconnect()
        }
    }

    private fun extension(contentType: String) = when (contentType.substringBefore(';').trim().lowercase()) {
        "audio/mp4", "audio/m4a", "audio/x-m4a", "audio/aac" -> "m4a"
        "audio/ogg", "audio/opus" -> "ogg"
        "audio/webm" -> "webm"
        "audio/wav", "audio/x-wav" -> "wav"
        "audio/mpeg" -> "mp3"
        else -> "m4a"
    }
}
