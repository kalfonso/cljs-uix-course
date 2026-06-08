# 06 · Modelling data transfer

This is the heart of the course. A WebSocket gives you a raw, bidirectional pipe
that carries strings. Everything above that — *what* a message means, how a reply
finds its request, how you validate input, how the protocol evolves — is something
**you design**. This lesson is that design.

> File for this lesson: `src/app/protocol.cljc`.

## Principle: one protocol, defined once, spoken by both ends

The single biggest advantage of full-stack Clojure is that the client and server
can *share source*. `app.protocol` is a `.cljc` file compiled into both the JVM
server and the browser client. Both ends import the same constructors, the same
type catalogue, and the same serialization code. The wire format **cannot drift**,
because there is only one definition of it.

Contrast with a typical JS/Java stack, where the message shape is implicitly
duplicated in two languages and kept in sync by hope, comments, or a code
generator. Here it's just a shared namespace.

## The envelope

Every message on the wire is **one map** with a small, fixed set of keys:

```clojure
{:type     :chat/send      ; a namespaced keyword: what happened / what's wanted
 :data     {...}           ; the payload — arbitrary Clojure data
 :id       #uuid "..."     ; present only when a reply is expected (a request)
 :reply-to #uuid "..."}    ; present only on a response, echoes the request's :id
```

Why these four:

- **`:type`** is a *namespaced keyword* (`:chat/send`, `:presence/update`).
  Namespacing groups related messages and prevents collisions as the protocol
  grows. It's also the perfect multimethod dispatch value.
- **`:data`** keeps the payload separate from the envelope metadata, so dispatch
  and correlation never have to reach into domain data.
- **`:id` / `:reply-to`** turn the same envelope into a request/response pair when
  needed. Their *absence* means "fire and forget."

That one shape expresses all three interaction patterns:

| Pattern | Looks like | Direction | Example |
|---------|-----------|-----------|---------|
| **Event** (fire-and-forget) | `:type` + `:data`, no id | either way | a "user is typing" ping |
| **Request/response (RPC)** | request has `:id`; response has `:reply-to` = that id | client → server → client | `:chat/send` → `:chat/ack` |
| **Push / broadcast** | `:type` + `:data`, server-initiated | server → client(s) | `:chat/new`, `:presence/update` |

## Constructors instead of raw maps

We never hand-write envelope maps at call sites. Small constructors keep the shape
in one place:

```clojure
(defn event    [type data]      {:type type :data data})
(defn request  [type data id]   {:type type :data data :id id})
(defn response [req type data]  {:type type :data data :reply-to (:id req)})
(defn new-id   [] #?(:clj (java.util.UUID/randomUUID) :cljs (random-uuid)))
(defn response? [msg] (some? (:reply-to msg)))
```

`response` takes the original request and copies its `:id` into `:reply-to`, so
the caller's correlation logic (lesson 07) is trivial. `new-id` is the first place
you see a reader conditional doing real work: UUIDs come from `java.util.UUID` on
the server and `random-uuid` in the browser, but callers just say `(new-id)`.

## A catalogue, not a guess

A protocol that lives only in scattered `defmethod`s is hard to learn. We keep an
explicit catalogue so both ends — and the next developer — can see every message
type, its direction, and its meaning:

```clojure
(def message-types
  {:chat/send       {:dir "C->S (request)"  :doc "Post a chat message; expects :chat/ack."}
   :chat/ack        {:dir "S->C (response)" :doc "Server accepted a :chat/send."}
   :chat/new        {:dir "S->C (push)"     :doc "A new message to broadcast to everyone."}
   :chat/history    {:dir "S->C (push)"     :doc "Recent messages, replayed on connect."}
   :presence/update {:dir "S->C (push)"     :doc "How many clients are connected."}
   :error           {:dir "S->C"            :doc "Something went wrong."}})
```

This is documentation that can't rot silently — it sits beside the code that uses
the keys.

## The wire format: why Transit

The socket carries strings, so we must serialize. Three realistic options:

- **JSON** — universal, but lossy for Clojure: keywords become strings, sets
  become arrays, you lose type information, and dates need manual handling. You'd
  spend effort re-hydrating data on both sides.
- **EDN** — Clojure's native notation; perfectly faithful and dependency-free
  (`pr-str` / `read-string`). Great choice, and a fine fallback. The downside is
  it's slower to parse and `read-string` needs care (use `clojure.edn/read-string`,
  never `read-string`, on untrusted input).
- **Transit** — designed exactly for this: a compact, fast, self-describing format
  with first-class Clojure semantics. Keywords stay keywords, sets stay sets,
  UUIDs and instants round-trip, nested maps just work. It has mature CLJ and CLJS
  implementations from Cognitect. **This is what we use.**

Transit means a message is the *same Clojure value* on both ends with zero manual
conversion. A `#uuid` you put in `:id` on the client arrives as a `java.util.UUID`
on the server; a `java.util.Date` you put in `:ts` on the server arrives as a
`js/Date` in the browser.

## The only code that touches the wire

`encode` / `decode` are the sole boundary between Clojure values and the string on
the socket. Reader conditionals give one API with a JVM and a browser
implementation:

```clojure
#?(:clj  (defn encode ^String [data]
           (let [out (ByteArrayOutputStream. 2048)]
             (transit/write (transit/writer out :json) data)
             (.toString out "UTF-8")))
   :cljs (defn encode [data]
           (transit/write (transit/writer :json) data)))

#?(:clj  (defn decode [^String s]
           (transit/read (transit/reader (ByteArrayInputStream. (.getBytes s "UTF-8")) :json)))
   :cljs (defn decode [s]
           (transit/read (transit/reader :json) s)))
```

The JVM Transit API works with streams (`ByteArrayOutputStream` /
`ByteArrayInputStream`); the CLJS API works directly with strings. The reader
conditional hides that asymmetry so the rest of the codebase only ever calls
`(proto/encode msg)` and `(proto/decode text)`. We use `:json` (Transit-over-JSON)
for readability and debuggability in the browser network panel; `:json-verbose`
exists if you want fully human-readable frames while learning, and `:msgpack` if
you later want smaller binary frames.

## Validate at the boundary, not everywhere

The client is untrusted. Any byte can arrive on `/chsk`. So the server validates
**inbound** messages against a schema before acting on them — once, at the edge —
and trusts them thereafter. We use **Malli** because its schemas are plain data and
work in `.cljc`:

```clojure
(def registry
  {:chat/send [:map
               [:author [:string {:min 1 :max 40}]]
               [:text   [:string {:min 1 :max 500}]]]})

(defn validate [{:keys [type data]}]
  (when-let [schema (get registry type)]
    (when-not (m/validate schema data)
      {:type type :errors (me/humanize (m/explain schema data))})))
```

`validate` returns `nil` for a good message, or a human-readable error map for a
bad one. In `app.ws/on-text` we call it before dispatch:

```clojure
(if-let [err (proto/validate msg)]
  (send! session (proto/event :error {:message "invalid message" :details (:errors err)}))
  (handle session msg))
```

Only inbound types we don't trust appear in `registry`; server-originated pushes
don't need runtime validation (though you can schema them for documentation and
tests). This "parse, don't validate everywhere" stance keeps the rest of the
server free of defensive checks.

> We scoped the schemas to `#?(:clj ...)` since validation runs on the server. If
> you want client-side validation too (e.g. to disable the Send button on invalid
> input), move the schemas out of the reader conditional — they're just data and
> compile fine in CLJS.

## Errors are messages too

Failures travel on the same channel as a first-class `:error` message rather than
silently dropping or closing the socket. The client can surface them. Modelling
errors *in* the protocol — instead of relying on transport-level close codes — is
what makes a real-time API debuggable.

## Designing for change (versioning & evolution)

Protocols outlive their first version. Some patterns that keep this one evolvable:

- **Namespaced types** give you room: add `:chat/edit`, `:chat/delete`,
  `:typing/start` without touching existing handlers — each is a new `defmethod`.
- **Additive payloads.** Adding a key to `:data` is backward-compatible: old
  clients ignore unknown keys, Transit doesn't care. Removing or renaming a key is
  breaking — prefer adding.
- **A protocol version.** For bigger shifts, stamp the handshake (a query param or
  a first `:hello` message carrying `{:protocol 2}`) and let the server branch or
  reject mismatches with a clear `:error`.
- **The catalogue + schemas are your contract tests.** Because they're data, you
  can write tests that assert every `:type` in `message-types` has a handler, and
  that example payloads satisfy their schema — catching drift before it ships.

## The shape of the whole thing

```
client                         wire (/chsk, Transit-JSON)              server
──────                         ──────────────────────────              ──────
(request! :chat/send {..})  ─► {:type :chat/send :data {..} :id #uuid} ─► validate ─► handle
                                                                                       │
                            ◄─ {:type :chat/ack :data {:id ..} :reply-to #uuid} ◄──────┤ (RPC reply)
                            ◄─ {:type :chat/new :data {..}}            ◄──────────────  ┘ (broadcast)
```

One envelope, three patterns, one serializer, one validator — all defined in a
single shared file. That is the model. Lesson 07 builds the client half that
turns `request!` into a Promise and routes pushes to the UI.

Next: **07 · The frontend WebSocket client.**
