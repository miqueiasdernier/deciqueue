package deciqueue.relay

/** Runs the reference relay on 127.0.0.1:<port> (default 8791), for local development. */
fun main(args: Array<String>) {
    val port = args.firstOrNull()?.toIntOrNull() ?: 8791
    val relay = RelayServer(port).start()
    println("DeciQueue relay on ${relay.url}")
    Thread.currentThread().join()
}
