# DeciQueue contract, version 1

DeciQueue is an app that shows a person the decisions other systems need
from them, one card at a time, and sends the answers back. Those systems are
its **clients**: a client keeps a queue of decisions for one person and
adapts it to this contract. The app knows nothing about any client beyond
what this contract carries.

The app and a client never call each other. They exchange **messages**
through a **mailbox** on a **relay**, an always-on service that stores
encrypted messages until they are read. The phone has no public address and
the client does not need one either: both only make outgoing requests.

Status: version 1 (2026-12). Adding fields or optional message types keeps
the version; changing the meaning of anything is version 2.

## 1. Connection link

The person taps "New connection" in the app. The app creates a mailbox on
its relay (§6) and shows the link:

```
https://<relay>/c/<mailbox>#k=<key>&p=<pairing>
```

- `<mailbox>`: the mailbox id.
- `k`: 32 random bytes, base64url without padding: the key every message is
  encrypted with (§2). It is after `#`, so a browser or HTTP client never
  sends it to the relay.
- `p`: a pairing code, 16 random bytes in base64url, valid once for
  10 minutes.

The person pastes the link into the client. The client claims the mailbox
with `p` (§6.2), receives its own relay token, and sends `hello` (§4.1).
The app shows "<client name> wants to connect. Accept?". Until the person
accepts, the app shows nothing else from that client: it keeps the other
messages and applies them, in order, once accepted. If they decline, the
app deletes the mailbox, and the client gets `404` from then on (§6.6).
The same happens when the person later disconnects the client. A link pairs one client: every client gets its own link.

A client must accept only `https` relays, except on loopback (tests).

## 2. Encryption

Each message is one JSON envelope (§3), encrypted with AES-256-GCM:

- key: `k` from the link;
- nonce: 12 random bytes, new for every message;
- additional data: the UTF-8 bytes of `<mailbox>/<direction>`, where the
  direction is `to-app` or `to-client`, so a message cannot be replayed in
  the other direction or another mailbox;
- what the relay stores: base64url(nonce ‖ ciphertext ‖ tag).

Either side drops a message that does not decrypt.

## 3. Envelope

```json
{"v":1, "id":"<unique>", "type":"<type>", "at":"<RFC 3339 UTC>", "body":{…}}
```

- Delivery is at least once: a receiver ignores an `id` it already handled.
- Unknown types and unknown fields are ignored.
- Times are RFC 3339 UTC strings; ids are opaque strings.

## 4. Client → app

### 4.1 `hello`

```json
{"name":"OpenPoet", "contract":1, "actions":["answer","complement","request_context","snooze","skip","mark","open","open_link"]}
```

Sent after claiming the mailbox and whenever the client changes what it
supports. `actions` lists the optional actions (§5) the client accepts;
`answer` is mandatory. The app hides the buttons of the others.

### 4.2 `card`

A card, new or changed, always complete. The app keeps the highest
`version` it has seen and ignores an older one.

```json
{"id":"…", "ref":"D-293", "owner":"Session X", "front":"DeciQueue",
 "question":"…", "context":"…",
 "kind":"choice | yes_no | open | read",
 "options":[{"id":"1","label":"Blue","consequence":"…","recommended":true}],
 "link":{"url":"…","label":"…","read_minutes":5,"protected":false},
 "urgency":"now | today | week | whenever", "effort":"quick | medium | long",
 "due_at":"…", "overdue":false, "blocks":"…", "authorizes":"…",
 "important":false, "skipped":false, "custom_answer":true,
 "status":"open | on_desk | snoozed | awaiting_context | answered | cancelled | declined",
 "snoozed_until":"…", "can_request_context":true,
 "context_request":{"text":"…","at":"…","state":"sent | received | answered","reply":"…"},
 "complement_until":"…",
 "answers":[{"option_id":"1","option_label":"Blue","text":"…","from_audio":false,"channel":"app","at":"…"}],
 "origin":{"kind":"agent | session | person","agent":"Ana","system":"…","project":"…",
           "session":"…","task":"…","artifact":"…","label":"…","url":"…"},
 "version":3}
```

- `kind`: `choice` (2 to 5 options), `yes_no` (exactly two options),
  `open` (free text, no options), `read` (read `link`, then answer; options
  optional).
- Limits the client keeps: `question` ≤ 200 characters, `context` ≤ 4000,
  option `label` ≤ 300, `consequence` ≤ 1000, answer text ≤ 4000,
  context `reply` ≤ 700. Texts arrive whole: a client that must shorten one
  drops whole sentences or items, never part of a word. Whoever writes a card
  by hand should stay near 700 for `context`, 120 for `label` and 300 for
  `consequence`: a card is read in seconds. (Until December 2026 these were
  the limits; an older app shows the longer texts too.)
- `question` says what is being decided. The name of the task or the artifact
  goes in `origin` only: the app leaves it out of the origin when the question
  has it.
- `link.protected`: the URL needs the person signed in to the client. The
  app opens it in the browser, where the person's session with the client
  applies (the full page: an OpenPoet artifact with its frame, questions and
  comments). It may also offer a read-only copy without signing in, through a
  one-time URL asked for with `open_link` (§5).
- `complement_until`: until when `complement` is accepted (absent: never).
- `custom_answer` (default `true`, also when absent): the person may answer
  with their own free text instead of an option, on every kind (`choice`,
  `yes_no`, `read`; `open` is always text). `false` only when the client
  declares a strict choice; the client then refuses a text-only answer with
  `invalid_value`. A text answer is `answer` with `text` and no `option_id`:
  the client keeps it as text and never turns it into an option.
- `status` `cancelled`: the owner withdrew the card. `declined`: the person
  deleted the card without answering (`decline`, §5); the client tells the
  owner that the person chose not to answer. Both are final.
- `origin`: where the card comes from, so the person knows who they answer.
  The client fills it from its own records (who owns the card, its project,
  session, task, artifact), never from the text of whoever asked. `kind`:
  `agent` (an agent acting for the client; `agent` is its display name),
  `session` (a work session of the client) or `person`. All other fields are
  optional: `system` (the platform behind the agent), `project`, `session`
  (its title), `task`, `artifact` (its title), `label` (an origin line the
  client's platform derives) and `url` (opens the origin in the browser). The
  app shows "<agent> pergunta" or the project first, the rest at the end of
  the opened card. A card without `origin` falls back to `front`, then `owner`, then the
  client's name; the app never shows an id. A change of origin may arrive at
  the same `version`: the app takes it.
- `owner`: a display name (the agent, or the project), never an id.

#### 4.2.1 Text format

The texts are plain text that may use a small subset of markdown. It is
optional: a client that sends plain text changes nothing, and an app that does
not draw the marks shows them as typed.

- `context`, `blocks`, `authorizes`, `consequence` and the context `reply` have
  **lines**. Each line is a paragraph, or a list item when it starts with `- `,
  `* `, `• ` or a number or letter (`1. `, `2) `, `(3) `, `a) `); the app keeps the
  numbers as sent. Two or more spaces before a marker nest the item; an
  indented line without a marker continues the item above. Blank lines only
  separate.
- Those fields, `question` and the option `label` may use `**bold**`,
  `*italic*`, `` `code` `` and `[label](https://…)`; a bare http(s) URL is a link
  too. In `question`, `label` and `consequence` the links are not tappable.
- Marks count only around whole words. `_` and `#` never mark anything, so
  names (`MAX_SIZE`), paths and globs need no escaping, and there is no escape
  character: put text with a doubtful `*` in a code span. The app may draw
  `snake_case` and `CONSTANT_CASE` names (with their `=value`) as code.
- An item may end in a labelled note, an arrow, up to a few words and a colon:
  `- Which color? → recommended: Blue`. The app sets the note apart. A line that
  is only a note (`→ recommended: Blue`) is said of the question itself.
- The app may break a long paragraph between sentences, and shows on the cover
  as many whole sentences of `context` as fit, those of an item included: put what matters first.
  Text inside one pair of bold or italic marks, code, brackets or quotes stays together.
- Everything else is shown as the characters sent: HTML, images, headings,
  tables, other URL schemes, a URL with a `user@` part. A link whose label has
  another site's address in it (a domain or an IP) shows the real host after it. The app drops control
  and text-direction override characters.
- The limits above count the characters sent, marks included. The person's own
  texts (answers, context requests) are never interpreted.

### 4.3 `card_gone`

```json
{"id":"…", "reason":"answered elsewhere"}
```

The card no longer needs the person (answered on another channel,
cancelled, declined, retired). The app removes it. A card the person
deleted (`decline`) has a `reason` starting with `declined`.

### 4.4 `queue`

The order and the counters, sent whenever they change. The client owns the
order; the app shows the cards in this order and never reorders them.

```json
{"order":["id3","id1","id7"], "on_desk":"id3",
 "decks":[{"id":"all","label":"All","count":7,"flow":true},
          {"id":"waiting","label":"Waiting for context","count":1,"flow":false}],
 "counts":{"open":7,"queued":5,"quick":3,"snoozed":2,"now":1,"on_desk":1,"awaiting_context":1,"skipped":0}}
```

- `order`: the open cards (queued and on the desk), first to last.
- `on_desk`: the card the person should see now (one at a time), or absent.
- `decks`: named views. A flow deck feeds the desk one card at a time; a
  list deck (`flow:false`) is browsed. The app opens a deck with `open`.
- Standard deck ids, which the app names in the person's language (the
  client's `label` is then only a fallback): `all` (every open card),
  `urgent`, `quick`, `important` (starred), `waiting` (waiting for context)
  and `skipped`. Any other id is the client's own deck, shown with its
  `label` as sent.
- What is in each deck comes from the card fields (§4.2), so the app filters
  the desk itself, at once, and can combine decks: `urgent` = `urgency`
  `now`, `overdue`, or `due_at` within 24 hours; `quick` = `effort` `quick`;
  `important` = `important`; `waiting` = status `snoozed` or
  `awaiting_context`; `skipped` = `skipped`. A client's own deck holds the
  cards whose `front` equals the deck's `label`. Standard decks combine as
  "and"; a client's own decks add up among themselves, within that client.
  The client's `count` is informative: the app counts the cards it has.

### 4.5 `result`

The outcome of an action (§5):

```json
{"op_id":"…", "ok":true, "card":{…}, "url":"…"}
{"op_id":"…", "ok":false, "error":{"code":"version_changed","message":"…"}}
```

`card` is the card after the action, when there is one. `url` answers
`open_link`. Error codes: `version_changed`, `already_answered`,
`not_actionable`, `invalid_value`, `not_supported`, `not_found`.

### 4.6 `goodbye`

The client disconnected. The app removes its cards and the connection.

## 5. App → client: `action`

```json
{"op_id":"<uuid>", "card_id":"…", "action":"answer", "version":3, …}
```

- `op_id`: chosen by the app. A client that sees an `op_id` again sends the
  first `result` again and does not act twice.
- `version`: the card version the person saw; the client refuses with
  `version_changed` when the card changed in between.

| `action` | Fields | Meaning |
|---|---|---|
| `answer` | `option_id` **or** `text`, `from_audio` | The answer. Never both: free text on a choice card is text, not an option. |
| `complement` | `text`, `from_audio` | Text added to an answer, until `complement_until`. |
| `request_context` | `text`, `from_audio` | "I can't decide yet: tell me X". Not an answer. The card goes to `awaiting_context` and comes back as a new `card` when the owner replies. |
| `snooze` | `minutes` (1 to 43200; default 240) | Out of the queue until then. |
| `skip` | `deck` (optional) | To the back of the deck. The client sends the new `queue`. |
| `mark` | `important` | The person's star. |
| `open` | `card_id` (optional), `deck` (optional) | Put a card on the desk: the given one, or the next of the deck. |
| `open_link` | — | A one-time, read-only URL for a `protected` link, in `result.url`, for reading it without signing in. |
| `presented` | — | The card was shown to the person. |
| `decline` | — | "Delete card": the person removes the card from the queue for good, without answering (a lost card, or one that makes no sense). Not an answer and authorizes nothing. The client closes it as `declined` (not `cancelled`), tells the owner that the person deleted the card and chose not to answer, answers with the card (status `declined`) and sends `card_gone`. The app offers it only when the client lists `decline` in `hello.actions`, behind a confirmation. |

Every action is answered by a `result`.

## 6. Relay API

The relay stores encrypted messages and never sees a key. Requests and
responses are JSON; errors are `{"error":{"code","message"}}`.
Authentication is `Authorization: Bearer <token>`. Only `GET /health`,
create (§6.1) and claim (§6.2, which needs the pairing code) take no token;
any other request without one gets `401 unauthenticated`.

### 6.1 Create (app)

`POST /v1/mailboxes` `{"pairing_hash":"<base64url sha256(p)>"}`
→ `201 {"mailbox":"…","app_token":"…","pairing_expires_at":"…"}`

### 6.2 Claim (client)

`POST /v1/mailboxes/{mailbox}/claim` `{"pairing":"<p>"}`
→ `201 {"client_token":"…"}`. A second claim, or one after the code
expired, gets `410 pairing_used`.

### 6.3 Messages

`POST /v1/mailboxes/{mailbox}/{direction}` with the sender's token and
`{"data":"<sealed>"}` → `201 {"seq":N}`. The app writes `to-client`; the
client writes `to-app`.

`GET /v1/mailboxes/{mailbox}/{direction}?after=N&wait=S` with the reader's
token → `200 {"messages":[{"seq":N,"data":"…"}],"last":N}`. `wait` (up to
25 seconds) holds the request until a message arrives.

`DELETE /v1/mailboxes/{mailbox}/{direction}?through=N` with the reader's
token: the reader acknowledges every message up to `N`; the relay may then
delete them. Unacknowledged messages are kept for 14 days.

### 6.4 Push

`PUT /v1/mailboxes/{mailbox}/push` with the app token and
`{"endpoint":"<UnifiedPush or Web Push endpoint>"}`: when a message lands in
`to-app`, the relay posts a body-less wake-up to the endpoint (at most one
every 30 seconds). The app then reads the mailbox. Nothing about the
message travels in the push. The endpoint must be https on a host that
resolves only to public addresses (no loopback, private, link-local or
unique-local ones), else `422 invalid_value`; the relay does not follow
redirects.

### 6.5 Transcription (optional)

`POST /v1/mailboxes/{mailbox}/transcribe` with the app token of a paired
mailbox and the recording as the body (`Content-Type: audio/*`, at most
1.5 MB) → `200 {"text":"…"}`. The app puts the text it got back in the
field, where the person reads and edits it, and sends it when they tap the
button, as typed text with `from_audio: true` (§5); the message contract does
not change. `from_audio` means part or all of the text was spoken. A relay without a transcription service answers
`503 transcription_unavailable`; a failing service gives
`502 transcription_failed`; `415` for a body that is not audio, `413` for
one too long, `429 too_many_transcriptions` past 60 an hour per mailbox.

This is the one exception to "the relay never sees content": the recording
passes through the relay to its transcription service in the clear (over
TLS), and neither keeps it. An app that wants none of this offers typed
text only.

### 6.6 Delete

`DELETE /v1/mailboxes/{mailbox}` with either token: the mailbox and its
messages are gone; the other side gets `404` from then on.

## 7. What stays with the client

The contract carries the outcome of rules that belong to the client: how a
card is created and deduplicated, which urgency is justified, how the order
is computed, when a snoozed card or one waiting for context comes back, and
who receives an answer. The app only shows what the client sends and sends
back what the person does.
