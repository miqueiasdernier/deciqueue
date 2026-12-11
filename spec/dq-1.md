# dq/1 — Decision Queue source protocol, version 1

A *source* is any system that keeps a queue of decisions for one person (the
owner of the account). A *client* (the DeciQueue app) shows the cards of one or
more sources and sends the person's answers back. The client knows nothing
about a source beyond this protocol: every source-specific concept is mapped
onto the fields below by the source itself.

Status: draft 1 (2026-12). Additive changes keep the version; anything that
breaks an existing client is `dq/2`.

## 1. Transport and conventions

- HTTPS, JSON (`application/json; charset=utf-8`), UTF-8. Plain HTTP is
  acceptable only on loopback (development, `adb reverse`).
- Every request except discovery and pairing carries
  `Authorization: Bearer <device credential>`.
- Times are RFC 3339 UTC strings. Ids are opaque strings.
- Unknown JSON fields must be ignored by both sides.
- Errors use an HTTP status and the body
  `{"error":{"code":"<snake_case>","message":"<human text>"}}`.

| Status | `code` examples | Meaning |
|---|---|---|
| 400 | `invalid_request` | malformed JSON or missing field |
| 401 | `unauthenticated` | missing, unknown or revoked credential |
| 403 | `forbidden` | credential lacks the scope |
| 404 | `not_found` | unknown card |
| 409 | `version_conflict`, `already_answered`, `not_actionable` | the card changed |
| 422 | `validation_failed` | value out of range (text too long, option unknown) |
| 501 | `not_supported` | capability not offered |

## 2. Discovery

`GET /.well-known/decision-queue` (no auth)

```json
{"protocol":"dq/1","name":"OpenPoet","base":"https://example.com/dq/1",
 "pairing":["code","link"],
 "capabilities":["answer","complement","request_context","skip","snooze",
                 "mark","presented","events","push.webpush","transcribe",
                 "open_ticket"]}
```

`base` may be absolute or relative to the discovery origin. `answer` and
`events` are mandatory; a client hides the actions whose capability is absent.

## 3. Pairing and credential

A source offers one or both pairing flows; discovery lists them in
`"pairing"` (`["code"]`, `["link"]` or both; absent means `["link"]`).

### 3.1 Code shown by the app (`code`, preferred)

The person types the source address in the client. The client starts a
request and shows the short code; the owner, signed in to the source, types
that code there. The source never shows a secret: the code is useless without
the owner's approval, and the secret the client polls with never leaves it.

`POST {base}/pair/start` `{"device_name":"POCO X8 Pro","platform":"android"}`
→ `201 {"device_code":"…","user_code":"K7QF-29MD","expires_at":"…","interval":3}`

- `device_code` is a secret kept by the client; `user_code` is what the
  person reads and types (case and dashes do not matter).
- Both expire together (recommended 10 minutes). A source may answer
  `429 too_many_requests` when too many requests wait for approval.

`POST {base}/pair/poll` `{"device_code":"…"}`, at most every `interval`
seconds:

| Status | Body | Meaning |
|---|---|---|
| 202 | `{"status":"pending"}` | the owner has not typed the code yet |
| 201 | same as `POST {base}/pair` below | approved: the credential, delivered once |
| 410 | `code_expired` | expired, or the credential was already delivered |
| 404 | `not_found` | unknown `device_code` |

How the owner approves is up to the source; it should show the device name
it just connected.

### 3.2 Link shown by the source (`link`)

The owner, already signed in to the source, asks it for a pairing link:

```
deciqueue://pair?base=<url-encoded base>&code=<one-time code>
```

The code is single use and short-lived (recommended 10 minutes). The client
exchanges it:

`POST {base}/pair` `{"code":"…","device_name":"POCO X8 Pro","platform":"android"}`
→ `201 {"device_id":"…","credential":"…","scopes":["decisions:read","decisions:answer"],"source":{"name":"OpenPoet"}}`

Errors: `404 not_found` or `410 code_expired` for a bad code.

### 3.3 Credential

- The source stores only a hash of the credential. It never expires by time;
  it ends when revoked (by the owner in the source, or by the client).
- `DELETE {base}/device` revokes the calling credential (`204`).

## 4. Card

```json
{
  "id": "c_123", "ref": "D-33",
  "question": "Which billing account is right?",
  "context": "Up to ~700 chars of plain text.",
  "kind": "choice",
  "options": [{"id":"1","label":"018A34","recommended":true},{"id":"2","label":"02B1"}],
  "urgency": "today", "effort": "quick",
  "due_at": null,
  "owner": {"label": "helena"},
  "status": "open",
  "version": 4,
  "important": false,
  "link": {"url":"https://example.com/app/artifact/x","label":"Plan","ticket":true},
  "url": "https://example.com/d/D-33",
  "answer": null,
  "updated_at": "2026-12-11T10:00:00Z"
}
```

- `kind`: `choice` (pick one option, free text allowed when the source
  accepts it), `yes_no` (exactly two options, the affirmative first; their
  ids are the source's), `open` (free text), `read`
  (open `link`, then answer `read`).
- `urgency`: `now` | `today` | `week` | `whenever`. `effort`: `quick` |
  `medium` | `long`.
- `status`: `open` | `awaiting_context` | `snoozed` | `answered` |
  `cancelled`. Only `open` and `snoozed` cards accept actions.
- `version` increases on every change. Actions may send `expected_version`.
- `link.ticket=true` means the URL needs authentication: get a one-time URL
  with `open_ticket` before opening it in a browser.
- `url` is the canonical link of the card. A source should make it an
  Android App Link that opens the client.
- `answer`: `{"option_id","option_label","text","from_audio","channel","at"}`.

## 5. Reading

`GET {base}/cards?since=<cursor>` →
`{"cards":[Card…],"decks":[{"id":"all","label":"All","count":7}],"cursor":"…"}`

- Without `since`: every card that is not finished (`open`,
  `awaiting_context`, `snoozed`).
- With `since`: every card that changed after the cursor, finished ones
  included, so the client can drop them.
- `deck=<id>` filters; the source advertises its decks. `all` always exists.
- The cursor is opaque. A source that cannot honour an old cursor answers
  `410 cursor_expired`; the client then reads without `since`.

`GET {base}/cards/{id}` → Card.

## 6. Actions

Every action is `POST {base}/cards/{id}/<action>` and carries an `op_id`
chosen by the client (UUID). **A source must treat a repeated `op_id` as the
same operation**: it returns the first result again, without applying it
twice. This is what lets a client retry from an offline outbox.

| Action | Body (besides `op_id`, optional `expected_version`) | Result |
|---|---|---|
| `answer` | `option_id` and/or `text`, `from_audio` | Card (`answered`) |
| `complement` | `text`, `from_audio` | Card |
| `request-context` | `text`, `from_audio` | Card (`awaiting_context`) |
| `skip` | — | Card |
| `snooze` | `minutes` (1–43200) | Card (`snoozed`) |
| `mark` | `important` (bool) | Card |
| `presented` | — | Card (the person is looking at it) |

The source records the channel of an action from the client as `app`.

## 7. Events

`GET {base}/events` (Server-Sent Events, `text/event-stream`).

```
id: <cursor>
event: card
data: <Card JSON>
```

- `Last-Event-ID` (or `?since=`) resumes after a cursor.
- `event: ping` with empty data at least every 30 s.
- The same cursor space as `GET /cards?since=`.

## 8. Push (`push.webpush`)

`POST {base}/push-subscriptions` `{"endpoint":"https://…","p256dh":"…","auth":"…"}`
→ `201 {"id":"…"}`; `DELETE {base}/push-subscriptions/{id}` → `204`.

The source sends a Web Push message (RFC 8291 encryption, RFC 8292 VAPID) to
the endpoint whenever a card of this owner is created or changes. The payload
is at most `{"ref":"D-33","urgency":"now"}`; the client fetches the card. An
endpoint that answers 404/410 is deleted by the source. UnifiedPush endpoints
are ordinary Web Push endpoints.

## 9. Optional

- `transcribe`: `POST {base}/transcribe` with the audio body
  (`audio/ogg`, `audio/webm`, `audio/mp4`) → `{"text":"…"}`.
- `open_ticket`: `POST {base}/open-ticket` `{"url":"…"}` →
  `{"url":"…"}`, a one-time URL valid for 60 s that authenticates a browser.
