# DeciQueue

An Android app for answering a queue of decisions, one card at a time. It is
not tied to any one system: every system that keeps decisions for you (a
*source*) speaks one small open protocol, [`dq/1`](spec/dq-1.md), and the app
shows the cards of every source you paired.

Status: **0.1, first increment**. Pairing by link, the open cards of every
source, answering by option or by free text, skip, snooze, asking for context,
and an offline outbox. Push notifications, QR scanning, audio and opening
linked documents come in the next increments.

## Layout

| Module | What it is |
|---|---|
| `spec/dq-1.md` | The source protocol. Sources implement it; the app only speaks it. |
| `:core` | Pure Kotlin/JVM: protocol client, models, pairing link, offline outbox. |
| `:fake` | A complete in-memory `dq/1` source, the reference implementation. |
| `:conformance` | The `dq/1` conformance suite. A source passes when it passes. |
| `:app` | The Android app (Kotlin, Jetpack Compose, minSdk 29). |

## Build and test

JVM modules (no Android SDK needed):

```sh
scripts/toolchain.sh          # JDK 17 + Gradle 8.10.2 under $HOME, once
source scripts/env.sh
gradle :core:test :conformance:test
```

Android app: any machine with an Android SDK (`ANDROID_HOME` set) runs
`gradle :app:assembleDebug`. The `:app` module is skipped when no SDK is found.

Run the fake source and pair an emulator with it:

```sh
gradle :fake:installDist && fake/build/install/fake/bin/fake 8790   # prints a pairing link
adb reverse tcp:8790 tcp:8790
```

In the app, type `http://127.0.0.1:8790` and tap Conectar; it shows a code.
Approve it as the owner would:

```sh
curl -d '{"user_code":"XXXX-XXXX"}' http://127.0.0.1:8790/_fake/approve
```

Or open the printed pairing link instead:
`adb shell am start -a android.intent.action.VIEW -d '<pairing link>'`.

Plain HTTP is accepted only for loopback (`127.0.0.1`, `localhost`); every
other source must use HTTPS.

### Running the conformance suite against your source

Subclass `deciqueue.conformance.DqConformance` and provide a `DqFixture`: the
source's origin, a way to mint a pairing code, a way to approve the code the
app shows (sources that offer `code` pairing) and a way to create an open
card (neither is part of the protocol, so each source supplies its own). See
`FakeConformanceTest` for the reference.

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
