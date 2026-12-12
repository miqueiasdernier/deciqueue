package deciqueue.relay

/**
 * Runs the relay. Settings come from the environment:
 *
 * - `RELAY_BIND` (default 127.0.0.1) and `RELAY_PORT` (default 8795): where it listens;
 * - `RELAY_DB` (default `relay.db`): the SQLite file;
 * - `RELAY_TRUSTED_PROXY`: the reverse proxy's address, whose X-Forwarded-For is believed;
 * - `RELAY_ALLOW_FROM`: comma-separated socket addresses allowed to connect (empty: any);
 * - `RELAY_TRANSCRIBE_KEY`: the key of an OpenAI-compatible transcription service; without it
 *   the relay does not transcribe. `RELAY_TRANSCRIBE_URL` (default Groq's), `RELAY_TRANSCRIBE_MODEL`
 *   (default whisper-large-v3-turbo) and `RELAY_TRANSCRIBE_LANGUAGE` (default pt) tune it.
 *
 * A first argument overrides the port (local development).
 */
fun main(args: Array<String>) {
    val env = System.getenv()
    val port = args.firstOrNull()?.toIntOrNull() ?: env["RELAY_PORT"]?.toIntOrNull() ?: 8795
    val bind = env["RELAY_BIND"] ?: "127.0.0.1"
    val database = env["RELAY_DB"] ?: "relay.db"
    val allow = env["RELAY_ALLOW_FROM"].orEmpty().split(',').map { it.trim() }.filter { it.isNotEmpty() }.toSet()
    val transcriber = env["RELAY_TRANSCRIBE_KEY"]?.takeIf { it.isNotBlank() }?.let { key ->
        OpenAiCompatibleTranscriber(
            url = env["RELAY_TRANSCRIBE_URL"]?.takeIf { it.isNotBlank() } ?: "https://api.groq.com/openai/v1/audio/transcriptions",
            key = key,
            model = env["RELAY_TRANSCRIBE_MODEL"]?.takeIf { it.isNotBlank() } ?: "whisper-large-v3-turbo",
            language = (env["RELAY_TRANSCRIBE_LANGUAGE"] ?: "pt").takeIf { it.isNotBlank() },
        )
    }
    val relay = RelayServer(port, bind, database, env["RELAY_TRUSTED_PROXY"]?.takeIf { it.isNotBlank() }, allow, transcriber = transcriber).start()
    Runtime.getRuntime().addShutdownHook(Thread { relay.stop() })
    println("DeciQueue relay on $bind:${relay.port} (database $database; transcription ${if (transcriber != null) "on" else "off"})")
    Thread.currentThread().join()
}
