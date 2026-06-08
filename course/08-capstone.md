# 08 · Capstone — the whole app, end to end

You've seen every piece. This lesson stitches them together by following a single
message all the way around the loop, then gives you exercises that extend the app
using only patterns you already have.

## A round trip, traced

A user in Tab A types "hello" and clicks **Send**. Here is every hop.

**1. UI event (`app.ui/chat`).** The form's `submit` fires:

```clojure
(ws/request! :chat/send {:author "ada" :text "hello"})
```

**2. Client RPC (`app.ws_client/request!`).** A `js/Promise` is returned. A fresh
`:id` is generated, `resolve` is stored in `:pending` under that id, and the
envelope is serialized and sent:

```clojure
(proto/request :chat/send {:author "ada" :text "hello"} id)
;; => {:type :chat/send :data {:author "ada" :text "hello"} :id #uuid "…"}
(.send socket (proto/encode that))     ; Transit-JSON string on the wire
```

**3. Wire.** The string travels over the open `/chsk` socket to Jetty.

**4. Jetty → listener (`app.ws`).** Jetty calls `onWebSocketText` on Tab A's
`Session$Listener`, which calls `on-text`. It decodes and validates:

```clojure
(proto/decode text)        ; back to the identical Clojure map
(proto/validate msg)       ; nil — author and text satisfy the schema
(handle session msg)       ; dispatch on :type
```

**5. Dispatch (`handle :chat/send`).** Builds a server-authoritative chat record
(server-generated `:id` and `:ts`), appends to `history`, then **two** sends:

```clojure
(send! session (proto/response msg :chat/ack {:id (:id chat)}))  ; back to Tab A only
(broadcast! (proto/event :chat/new chat))                        ; to Tab A AND Tab B
```

**6a. The ack returns (RPC).** Tab A's socket receives a message with
`:reply-to` = its request id. `on-message` sees `proto/response?` is true, looks up
`:pending`, and resolves the Promise. Back in the UI, `.then` clears the input box.

**6b. The broadcast arrives (push).** *Both* tabs receive `:chat/new`.
`on-message` sees it's not a response, calls `deliver-push!`, which invokes the
`:chat/new` subscriber registered by `app.ui/chat`, which does
`(set-messages #(conj % m))`. React re-renders; the message appears in both tabs.

Notice the message Tab A sees is the one that came back over the broadcast, not a
local optimistic copy — so every client, including the sender, displays the exact
same server-ordered record. That's a deliberate modelling choice: the server is
the source of truth.

**Presence**, separately, rides the same machinery: every `on-open` / `on-close`
broadcasts `:presence/update`, and the badge/"N online" text updates in every tab.

## Why the layering pays off

Count the responsibilities and where they live:

- **`protocol.cljc`** — message shapes, serialization, validation. Shared.
- **`ws.clj`** — Jetty transport + server behaviour (dispatch, broadcast, state).
- **`ws_client.cljs`** — browser transport (reconnect, RPC, push routing).
- **`ui.cljs`** — rendering only; talks to four transport functions.

No layer reaches across two boundaries. The UI doesn't know about Jetty; the
transport doesn't know about React; the protocol doesn't know about either. You
can change the wire format (swap Transit for EDN) by editing *one* function in
*one* file, and nothing else moves.

## Exercises

These extend the app using only patterns already in the codebase. Each is a small,
satisfying loop.

### 1. "User is typing…" (fire-and-forget event)
- Client: on input change, `(ws/send! :typing/start {:author author})` (throttle
  it).
- Server: add `(defmethod handle :typing/start …)` that broadcasts
  `:typing/update` with the set of currently-typing authors.
- Client: `subscribe!` to `:typing/update` and render a hint under the composer.
- *Teaches:* a pure event with no reply, server fan-out of derived state.

### 2. Server-assigned display names (handshake data)
- In `app.ws/on-open`, generate a guest name and send it as a `:session/welcome`
  push.
- Client: store it and pre-fill the author field.
- *Teaches:* using the connection lifecycle to seed client state.

### 3. Message validation feedback (shared schema)
- Move the `:chat/send` schema out of the `#?(:clj …)` conditional so it compiles
  in CLJS too.
- Client: validate input with Malli before enabling Send.
- *Teaches:* one schema, enforced on both ends — the full `.cljc` payoff.

### 4. Delete a message (RPC with authorization)
- Add `:chat/delete` (request) → `:chat/deleted` (broadcast).
- Server: only allow deletion if the requester is the author (track author per
  session from exercise 2).
- *Teaches:* request/response plus an authorization rule in `handle`.

### 5. Rooms (routing key in the envelope)
- Add `:room` to the chat payload and to the `clients` registry value.
- Make `broadcast!` take a room and only send to sessions in it.
- *Teaches:* selective fan-out — the step from "chat" to "Slack."

### 6. Heartbeat (transport robustness)
- Client: every 20s, if connected, `(ws/send! :ping {})`.
- Server: reply `:pong`; client tracks last-pong and force-reconnects if stale.
- *Teaches:* detecting half-open sockets the browser's `onclose` misses.

## Where to read next in the code

If you want to cement it, read the files in this order with the lessons beside
them: `protocol.cljc` (06) → `ws.clj` (05) → `server.clj` + `handler.clj` (04) →
`ws_client.cljs` (07) → `ui.cljs` + `client.cljs` (02). Then do exercise 1 — it
touches every layer and takes about twenty minutes.

Next: **09 · Production & security.**
