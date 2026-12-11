# DeciQueue relay

The relay holds encrypted messages between the DeciQueue app and the clients
paired with it (contract: `spec/deciqueue-v1.md`, section 6). It never sees a
key: messages are sealed end to end, and a push wake-up carries no content.

- One process, JDK 17+, data in one SQLite file (`RELAY_DB`).
- Listens on `RELAY_BIND:RELAY_PORT` (default `127.0.0.1:8795`), plain HTTP:
  put it behind a reverse proxy that terminates TLS.
- `RELAY_ALLOW_FROM` limits which socket addresses may connect (the proxy).
- `GET /health` answers `{"ok":true}`.
- Mailboxes not claimed within a day of their pairing expiring, and messages
  older than 14 days, are dropped.

## Run it as a service

```sh
source scripts/env.sh          # JDK 17 + Gradle
relay/deploy/install.sh        # builds and installs the user unit
$EDITOR ~/.config/deciqueue-relay/relay.env
systemctl --user enable --now deciqueue-relay
loginctl enable-linger "$USER" # keep it up without a login session
```

The reverse proxy needs a long read timeout (reads wait up to 25 s), no
response buffering and a request body limit of about 128 KB:
see `relay/deploy/nginx.conf.example`.

## Develop

`gradle :relay:run` starts it on port 8795 with `relay.db` in the working
directory; `gradle :v1:test` runs the client library against it.
