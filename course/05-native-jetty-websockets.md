# 05 · Native Jetty WebSockets

This is the backend's centre of gravity. We use **Jetty 12's own WebSocket API** —
no Sente, no `http-kit`, no `ring-websocket` adapter, no other library. Everything
here is a class from the `jetty-websocket-jetty-*` jars Slipway already brings.

> File for this lesson: `src/app/ws.clj`.

## What a WebSocket actually is

A WebSocket starts life as a normal HTTP `GET` carrying upgrade headers:

```
GET /chsk HTTP/1.1
Host: localhost:3000
Connection: Upgrade
Upgrade: websocket
Sec-WebSocket-Version: 13
Sec-WebSocket-Key: <base64 random>
Origin: http://localhost:3000
```

If the server accepts, it replies `101 Switching Protocols` and the same TCP
connection becomes a **full-duplex, message-framed** channel: either side can send
"frames" (text or binary) at any time until someone closes it. That bidirectional,
server-can-speak-first nature is what makes it right for chat, presence, live
updates — anything where polling would be wasteful.

The HTTP request that opens it is the **handshake**. Crucially, your code runs
*during* the handshake (still an HTTP request, with cookies/headers/session
available) and can **accept or reject** before the upgrade completes. That's where
authorization belongs (lesson 09).

## The four Jetty types you need

| Type | Role |
|------|------|
| `WebSocketUpgradeHandler` | A Jetty handler that intercepts upgrade requests and routes them to a creator by path. |
| `WebSocketCreator` | Per-handshake decision: accept (return an endpoint) or reject (write a response, return `nil`). |
| `Session$Listener$AutoDemanding` | Your **endpoint**: the object whose methods Jetty calls on open/close/error/text/binary. |
| `Session` | One live connection. You call `.sendText`, `.sendBinary`, `.isOpen`, `.close` on it. |

Two more supporting types: `org.eclipse.jetty.websocket.api.Callback`
(completion callback for sends/closes; `Callback/NOOP` when you don't care) and
`ServerWebSocketContainer` (the per-context object where you set limits and add
path mappings).

## Wiring the upgrade handler

```clojure
(defn upgrade-handler
  (^WebSocketUpgradeHandler [^Server server ^ContextHandler ctx path-spec]
   (WebSocketUpgradeHandler/from
    server ctx
    (fn [container]                                  ; a ServerWebSocketContainer
      (.setIdleTimeout container (Duration/ofMillis 300000))
      (.setMaxTextMessageSize container 65536)
      (.addMapping container path-spec (creator))))))
```

`WebSocketUpgradeHandler/from` is the Jetty 12 factory. It hands you the
container; you tune it (idle timeout, max message size, buffer sizes, fragment
behaviour — the same knobs Slipway exposes under `:slipway.websockets`) and
register one or more `path-spec → creator` mappings. We map `/chsk` to our
creator. `app.server` then nests this handler in the chain (lesson 04).

## The creator: accept or reject

```clojure
(defn- creator ^WebSocketCreator []
  (reify WebSocketCreator
    (createWebSocket [_ req resp cb]
      (let [ring-req (request/request-map req resp)]   ; Slipway: Jetty → Ring map
        (if (authorized? ring-req)
          (listener)                                   ; ACCEPT → endpoint object
          (do (response/update-response req resp {:status 403 :body "Forbidden"})
              (.succeeded cb)                          ; we wrote the response
              nil))))))                                ; REJECT → no upgrade
```

`reify` creates an anonymous instance of the Jetty interface. `createWebSocket`
receives the upgrade request/response plus a Jetty callback. Return your endpoint
to accept; write a response and return `nil` to reject. We borrow Slipway's
`slipway.request/request-map` to get a familiar Ring map for the authorization
check (origin, CSRF, session — see lesson 09). The base example's `authorized?`
returns `true`; the hook is there for you to fill in.

## The endpoint: a `Session$Listener`

```clojure
(defn- listener ^Session$Listener$AutoDemanding []
  (let [session (atom nil)]                            ; capture the live Session
    (reify Session$Listener$AutoDemanding
      (^void onWebSocketOpen [_ ^Session s]
        (on-open (reset! session s)))
      (^void onWebSocketClose [_ ^int status ^String reason ^Callback cb]
        (on-close @session status reason)
        (reset! session nil)
        (when cb (.succeed cb)))
      (^void onWebSocketError [_ ^Throwable error]
        (log/debug "websocket error:" (some-> error .toString)))
      (^void onWebSocketText [_ ^String message]
        (on-text @session message))
      (^void onWebSocketBinary [_ ^ByteBuffer _payload ^Callback cb]
        (when cb (.succeed cb))))))                    ; we ignore binary frames
```

A few things worth understanding:

- **`AutoDemanding`.** Jetty 12's WebSocket reads are demand-driven: after each
  message you must "demand" the next one. The `AutoDemanding` flavour of the
  listener does that automatically, so we never call `.demand` ourselves. (The
  non-auto variant exists for advanced backpressure control — lesson 09.)
- **Capturing the `Session`.** `onWebSocketOpen` is the only place Jetty hands us
  the `Session`. We stash it in an atom closed over by this listener instance so
  the other callbacks (and our app logic) can reach it.
- **One listener per connection.** `creator` calls `(listener)` for *each*
  accepted handshake, so every client gets its own instance and its own captured
  session. State shared across clients (the registry, history) lives in
  namespace-level atoms instead.
- **Type hints (`^void`, `^Session`, …).** These let Clojure emit the exact method
  overrides Jetty's interface declares, avoiding reflection and overload ambiguity.
  Match them to the interface signatures.

## Sending frames

```clojure
(defn send! [^Session session msg]
  (when (.isOpen session)
    (.sendText session (proto/encode msg) Callback/NOOP)))
```

To push data you call `.sendText` on a `Session` with a `String` and a `Callback`.
We always send Transit strings (lesson 06). `Callback/NOOP` means "fire and forget,
don't notify me when the network write completes." For broadcast we just loop over
every registered session:

```clojure
(defn broadcast! [msg]
  (doseq [^Session session (keys @clients)]
    (send! session msg)))
```

That two-line `broadcast!` is the whole reason WebSockets beat polling: the server
initiates, instantly, to everyone.

## Lifecycle → application logic

The listener's callbacks delegate to small functions that hold the app's
behaviour:

- **`on-open`** registers the session in the `clients` atom, replays message
  `history` to the newcomer (`:chat/history`), and broadcasts the new presence
  count.
- **`on-text`** decodes the frame, validates it against the protocol schema, and
  dispatches it (next section).
- **`on-close`** removes the session and broadcasts the updated presence count.

`clients` and `history` are `defonce` atoms at namespace scope — the server's
entire shared state, inspectable live from the REPL (`@app.ws/clients`).

## Dispatch with a multimethod

Inbound messages are routed by their `:type` using a multimethod — clean,
open for extension, and a very Clojure way to model a protocol:

```clojure
(defmulti handle (fn [_session msg] (:type msg)))

(defmethod handle :chat/send [^Session session {:keys [data] :as msg}]
  (let [chat {:id (proto/new-id) :author (:author data) :text (:text data) :ts (Date.)}]
    (swap! history #(->> (conj % chat) (take-last 50) vec))
    (send! session (proto/response msg :chat/ack {:id (:id chat)}))  ; RPC reply
    (broadcast! (proto/event :chat/new chat))))                     ; push to all

(defmethod handle :default [^Session session msg]
  (send! session (proto/event :error {:message (str "unknown type " (:type msg))})))
```

Adding a new server feature is just another `defmethod` — no central dispatch to
edit. This is where the protocol from lesson 06 meets the transport.

## "But the simple Slipway way is shorter…"

It is, and you should know it exists. Slipway's *built-in* WebSocket handler will,
if your Ring handler returns `{:slipway.sente/server-adapter {:on-open … :on-close
… :on-message …}}`, build a native Jetty `Session$Listener` from that callback map
for you — no `reify`, no custom handler defmethod. Despite the keyword's name, a
plain callback map does **not** invoke Sente; it just reifies a Jetty listener.

We took the explicit route because the course's goal is for *you* to understand
Jetty's WebSocket model — the upgrade, the creator, the listener, the session —
not to hide it behind a Slipway convenience. Now that you've seen the full
machinery, the shortcut is a legitimate option for real projects: same native
Jetty underneath, less ceremony. Everything you learned about sessions, sending,
and lifecycle transfers directly.

Next: **06 · Modelling data transfer** — the protocol both ends share.
