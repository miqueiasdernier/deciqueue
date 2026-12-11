package deciqueue.conformance

import deciqueue.core.Kind
import deciqueue.core.Option
import deciqueue.fake.FakeSource
import deciqueue.fake.NewCard

/** The suite against the in-process fake source: the reference implementation. */
class FakeConformanceTest : DqConformance() {
    override val fixture: DqFixture = object : DqFixture {
        private val fake = shared
        override val origin = fake.origin
        override fun newPairCode() = fake.newPairCode().code
        override fun approve(userCode: String) = fake.approvePairRequest(userCode) ?: error("no request $userCode")
        override fun newCard(kind: String) = fake.addCard(
            NewCard("Pergunta de conformidade ($kind)?", kind,
                if (kind == Kind.CHOICE) listOf(Option("a", "A", true), Option("b", "B")) else emptyList()),
        ).id
    }

    companion object {
        private val shared by lazy { FakeSource().start() }
    }
}
