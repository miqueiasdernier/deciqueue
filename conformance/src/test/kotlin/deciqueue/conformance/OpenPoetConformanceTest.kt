package deciqueue.conformance

import deciqueue.core.DqJson
import deciqueue.core.Kind
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.jupiter.api.condition.EnabledIfSystemProperty

/**
 * The suite against an OpenPoet instance reached on loopback, e.g.
 * `gradle :conformance:test -Pdq.openpoet=http://127.0.0.1:8080`.
 * Pairing codes and cards are created through OpenPoet's own REST API with
 * the per-install UI cookie, which OpenPoet hands to a loopback page load.
 */
@EnabledIfSystemProperty(named = "dq.openpoet", matches = "https?://.+")
class OpenPoetConformanceTest : DqConformance() {
    override val fixture: DqFixture = object : DqFixture {
        private val origin0 = System.getProperty("dq.openpoet").trimEnd('/')
        private val http = OkHttpClient()
        private val json = "application/json".toMediaType()
        private val cookie: String by lazy {
            http.newCall(Request.Builder().url("$origin0/").header("Accept", "text/html").build()).execute().use { resp ->
                resp.headers("Set-Cookie").firstOrNull { it.startsWith("openpoet_ui=") }?.substringBefore(';')
                    ?: error("OpenPoet did not hand out the UI cookie; is it on loopback?")
            }
        }

        override val origin = origin0

        private fun post(path: String, body: String): JsonObject =
            http.newCall(Request.Builder().url(origin0 + path).header("Cookie", cookie)
                .post(body.toRequestBody(json)).build()).execute().use { resp ->
                val text = resp.body!!.string()
                check(resp.isSuccessful) { "POST $path -> ${resp.code}: $text" }
                DqJson.parseToJsonElement(text).jsonObject
            }

        override fun newPairCode(): String = post("/api/dq/pair-codes", "{}")["code"]!!.jsonPrimitive.content

        override fun approve(userCode: String): String =
            post("/api/dq/pair-requests/approve", """{"user_code":${DqJson.encodeToString(userCode)}}""")["device_name"]!!.jsonPrimitive.content

        override fun newCard(kind: String): String {
            val options = if (kind == Kind.CHOICE) ""","options":[{"label":"A"},{"label":"B"}],"recommended":"1"""" else ""
            val body = """{"question":"Conformidade dq/1 ($kind)?","context":"Card criado pela suíte de conformidade dq/1 do DeciQueue; pode ser ignorado.","kind":"$kind","urgency":"whenever","effort":"quick"$options}"""
            return post("/api/decisions", body)["card"]!!.jsonObject["id"]!!.jsonPrimitive.content
        }
    }
}
