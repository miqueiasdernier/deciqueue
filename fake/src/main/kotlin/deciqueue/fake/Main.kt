package deciqueue.fake

import deciqueue.core.Kind
import deciqueue.core.Option

/**
 * Runs the fake source on 127.0.0.1:<port> (default 8790) with a few sample
 * cards and prints a pairing link. For the emulator: `adb reverse tcp:8790 tcp:8790`.
 */
fun main(args: Array<String>) {
    val port = args.firstOrNull()?.toIntOrNull() ?: 8790
    val fake = FakeSource(port, name = "Fake").start()
    fake.addCard(NewCard("Qual conta de faturamento usar?", Kind.CHOICE,
        listOf(Option("1", "018A34", true), Option("2", "02B1C9")),
        context = "Duas contas aparecem no console; só uma tem o papel de faturamento.", urgency = "now"))
    fake.addCard(NewCard("Posso subir a versão 1.2 hoje?", Kind.YES_NO, urgency = "today"))
    fake.addCard(NewCard("O que falta no plano de testes?", Kind.OPEN, effort = "medium", urgency = "week"))
    val code = fake.newPairCode()
    println("fake dq/1 source on ${fake.origin}")
    println("pair link: ${code.link}")
    println("to approve a code the app shows: curl -d '{\"user_code\":\"XXXX-XXXX\"}' ${fake.origin}/_fake/approve")
    Thread.currentThread().join()
}
