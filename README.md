# DeciQueue

An Android app for answering a queue of decisions, one card at a time. The
app owns one open contract, [DeciQueue v1](spec/deciqueue-v1.md); every system
that keeps decisions for you (a *client*: OpenPoet, myLifeOS, yours) adapts to
it. Nothing in the app is specific to one client.

The app connects by a link it shows: tap **New connection**, paste the link
into the client, accept it in the app. Messages go through a mailbox on a
relay, encrypted end to end with a key that never leaves the link.

Status: **0.2**. Connection by link, accept or decline, the client's cards in
the client's order with one card on the desk, answering by option, by free
text or by voice (transcribed by the relay into the field, to be read and
edited before it is sent), skip, snooze, star, asking for
context, decks filtered on the card fields (combinable), links opened in the
browser (or read once without signing in), an offline outbox, notifications
while the app is closed, and a Settings page for connections, notifications
and the microphone; every card says who asks (the agent, or the project,
session, task and artifact). Card texts may use a small, safe subset of
markdown (contract §4.2.1), and plain text stays readable. Free text is an
answer on every card unless the client declares a strict choice, and a lost
card can be deleted without an answer (behind the card's menu and a
confirmation; its owner is told). QR and complements come next.

Notifications never carry content through a third party. The relay posts a
body-less wake-up to a [UnifiedPush](https://unifiedpush.org) endpoint (a
distributor the person picks, such as ntfy, which can be self-hosted); the
app then reads its encrypted mailboxes and builds the notification on the
phone. Without a distributor, a background check every 15 minutes does the
same with no third party at all.

## Layout

| Module | What it is |
|---|---|
| `spec/deciqueue-v1.md` | The contract. Clients implement it; the app only speaks it. |
| `:v1` | Pure Kotlin/JVM: link, encryption, messages, relay client, and the app engine (connections, cards, outbox). |
| `:relay` | The relay: encrypted mailboxes in SQLite, long poll, push wake-ups. See `relay/README.md`. |
| `:fake` | A complete in-memory client, the reference for client authors. |
| `:app` | The Android app (Kotlin, Jetpack Compose, minSdk 29). |

## Build and test

JVM modules (no Android SDK needed):

```sh
scripts/toolchain.sh          # JDK 17 + Gradle 8.10.2 under $HOME, once
source scripts/env.sh
gradle :v1:test :fake:test
```

Android app: any machine with an Android SDK (`ANDROID_HOME` set) runs
`gradle :app:assembleDebug -Pdeciqueue.relay=https://relay.example.com`
(the relay can also be typed on the New connection screen). The `:app`
module is skipped when no SDK is found.

Try the app against the fake client on an emulator:

```sh
gradle :relay:installDist :fake:installDist
RELAY_PORT=8797 RELAY_DB=/tmp/relay.db relay/build/install/relay/bin/relay &
adb reverse tcp:8797 tcp:8797
# In the app: relay http://127.0.0.1:8797, Create connection link, Copy.
fake/build/install/fake/bin/fake '<the link>'
```

Plain HTTP is accepted only for loopback (`127.0.0.1`, `localhost`); every
other relay must use HTTPS.

## Release signing

Release builds are signed with an upload key read only from the environment
(`DQ_UPLOAD_KEYSTORE`, `DQ_UPLOAD_KEYSTORE_PASSWORD`, `DQ_UPLOAD_KEY_ALIAS`,
`DQ_UPLOAD_KEY_PASSWORD`). Keys are never committed. Distribution is through
Google Play (internal testing first).

## Contributing

Before each commit and push the publish guard runs (`ops/publish-guard/guard.sh`,
installed as git hooks): no secrets, internal addresses or personal paths in
the history. Fixtures use `example.com`.

## License

MIT, see [LICENSE](LICENSE).
