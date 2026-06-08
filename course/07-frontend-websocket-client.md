# 07 · The frontend WebSocket client

The server half is done. Now the browser half: a small module that owns the raw
`js/WebSocket` and exposes a clean API to the UI — `connect!`, `send!`,
`request!`, `subscribe!`, `on-status`. The React layer never sees a socket.

> File for this lesson: `src/app/ws_client.cljs`.

## One atom holds everything

```clojure
(defonce ^:private state
  (atom {:socket    nil
         :status    :disconnected   ; :disconnected | :connecting | :connected
         :pending   {}              ; request-id -> resolve fn   (RPC correlation)
         :listeners {}              ; event-type -> #{handler}   (server pushes)
         :backoff   1000}))
```

`defonce` keeps this state alive across hot reloads (so reconnect logic and
pending requests survive a code change). Everything the client tracks — the live
socket, connection status, outstanding RPCs, push subscriptions, and the current
reconnect backoff — lives in this single atom.

## Connecting (same origin)

```clojure
(defn- ws-url []
  (let [loc js/window.location
        scheme (if (= "https:" (.-protocol loc)) "wss" "ws")]
    (str scheme "://" (.-host loc) "/chsk")))
```

Because the Slipway server serves the page *and* the socket, the URL is derived
from `window.location`: `ws://` for http, `wss://` for https, same host, path
`/chsk`. No hard-coded host, and it automatically upgrades to secure WebSockets in
production.

`connect!` constructs the socket and wires its four callbacks — the imperative JS
edge we talked about in lesson 01:

```clojure
(defn connect! []
  (when (not= :connected (:status @state))
    (set-status! :connecting)
    (let [socket (js/WebSocket. (ws-url))]
      (swap! state assoc :socket socket)
      (set! (.-onopen socket)    (fn [_] (swap! state assoc :backoff 1000)
                                          (set-status! :connected)))
      (set! (.-onmessage socket) on-message)
      (set! (.-onclose socket)   (fn [_] (schedule-reconnect!)))
      (set! (.-onerror socket)   (fn [_] (.close socket))))))
```

On error we just `.close`, which triggers `onclose`, which schedules a reconnect —
so there's a single recovery path no matter how the connection drops.

## Auto-reconnect with backoff

```clojure
(defn- schedule-reconnect! []
  (let [delay (min (:backoff @state) 16000)]
    (set-status! :disconnected)
    (js/setTimeout connect! delay)
    (swap! state update :backoff #(* 2 (or % 1000)))))
```

Each failed attempt doubles the wait (1s → 2s → 4s … capped at 16s), and a
successful `onopen` resets it to 1s. This **exponential backoff** keeps a single
client from hammering a server that's restarting, while still recovering quickly
from a brief blip. It's the minimum every production WebSocket client needs and
the thing tutorials usually skip.

> Real apps add more: a heartbeat/ping to detect dead-but-not-closed sockets, a
> cap on total retries, and re-sending application state on reconnect (here, the
> server's `:chat/history` replay does that for us — the client gets caught up
> automatically on every reconnect).

## RPC: turning a request into a Promise

This is the client side of the request/response pattern from lesson 06. We send a
request with a fresh `:id`, store a `resolve` function under that id, and resolve
it when a response with a matching `:reply-to` arrives:

```clojure
(defn request!
  ([type data] (request! type data 10000))
  ([type data timeout-ms]
   (js/Promise.
    (fn [resolve reject]
      (let [id (proto/new-id)]
        (swap! state assoc-in [:pending id] resolve)
        (js/setTimeout
         (fn [] (when (get-in @state [:pending id])
                  (swap! state update :pending dissoc id)
                  (reject (js/Error. "request timed out"))))
         timeout-ms)
        (raw-send! (proto/request type data id)))))))
```

The `:pending` map is the correlation table. The timeout guards against a reply
that never comes (server crash, dropped frame) so a caller's Promise never hangs
forever. The UI uses it like any Promise:

```clojure
(-> (ws/request! :chat/send {:author author :text text})
    (.then  (fn [ack] (set-text "")))
    (.catch (fn [err] (js/console.error err))))
```

## Routing inbound messages

`on-message` decodes once, then forks on whether it's a response or a push —
exactly mirroring the server's envelope model:

```clojure
(defn- on-message [event]
  (let [msg (proto/decode (.-data event))]
    (if (proto/response? msg)
      (when-let [resolve (get-in @state [:pending (:reply-to msg)])]   ; RPC reply
        (swap! state update :pending dissoc (:reply-to msg))
        (resolve (:data msg)))
      (deliver-push! msg))))                                           ; server push
```

`proto/response?` (shared from the protocol) is the only thing the client needs to
tell the two apart — again, no duplicated logic across the boundary.

## Push subscriptions

For server-initiated events the UI registers handlers by type:

```clojure
(defn subscribe! [event-type handler]
  (swap! state update-in [:listeners event-type] (fnil conj #{}) handler)
  (fn unsubscribe [] (swap! state update-in [:listeners event-type] disj handler)))

(defn- deliver-push! [{:keys [type data]}]
  (doseq [h (get-in @state [:listeners type])] (h data)))
```

`subscribe!` returns an **unsubscribe** function — which is exactly what a React
`use-effect` cleanup wants (lesson 02). That's how `app.ui/chat` wires
`:chat/new`, `:chat/history`, and `:presence/update` to its state setters and
tears them down cleanly on unmount.

## Connection status for the UI

A tiny pub/sub lets the UI show a live connection badge without polling:

```clojure
(defn on-status [f] (swap! status-listeners conj f) f)
(defn- set-status! [s]
  (swap! state assoc :status s)
  (doseq [f @status-listeners] (f s)))
```

`app.ui/chat` calls `(ws/on-status set-status)` so the badge turns amber while
connecting, green when connected, red when dropped — driven entirely by the
transport layer.

## The shape of the client API

The UI's entire contract with the network is five functions:

| Function | Purpose |
|----------|---------|
| `connect!` | open the socket (idempotent; safe to call once on mount) |
| `send!` | fire-and-forget event to the server |
| `request!` | RPC; returns a Promise resolved by the matching response |
| `subscribe!` | register a handler for a server push type; returns unsubscribe |
| `on-status` | observe connection status |

Everything else — reconnect, correlation, serialization — is hidden. That's the
payoff of modelling the protocol well: the UI is small because the transport is
principled.

Next: **08 · Capstone** — read the whole app end to end.
