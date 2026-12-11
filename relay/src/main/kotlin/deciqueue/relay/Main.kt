package deciqueue.relay

/**
 * Runs the relay. Settings come from the environment:
 *
 * - `RELAY_BIND` (default 127.0.0.1) and `RELAY_PORT` (default 8795): where it listens;
 * - `RELAY_DB` (default `relay.db`): the SQLite file;
 * - `RELAY_TRUSTED_PROXY`: the reverse proxy's address, whose X-Forwarded-For is believed.
 *
 * A first argument overrides the port (local development).
 */
fun main(args: Array<String>) {
    val env = System.getenv()
    val port = args.firstOrNull()?.toIntOrNull() ?: env["RELAY_PORT"]?.toIntOrNull() ?: 8795
    val bind = env["RELAY_BIND"] ?: "127.0.0.1"
    val database = env["RELAY_DB"] ?: "relay.db"
    val relay = RelayServer(port, bind, database, env["RELAY_TRUSTED_PROXY"]?.takeIf { it.isNotBlank() }).start()
    Runtime.getRuntime().addShutdownHook(Thread { relay.stop() })
    println("DeciQueue relay on $bind:${relay.port} (database $database)")
    Thread.currentThread().join()
}
