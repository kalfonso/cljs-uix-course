(ns app.ws-client
  "Browser-side WebSocket client. Speaks the SAME app.protocol the server speaks,
   so messages are just Clojure maps in and out.

   Responsibilities:
     * open the connection to /chsk (same origin as the page)
     * auto-reconnect with backoff when the socket drops
     * RPC: `request!` returns a Promise that resolves when the server's response
       (matching :reply-to) arrives
     * push: `subscribe!` registers a handler for server-initiated event types

   The UI never touches the raw js/WebSocket - it only calls request!, send! and
   subscribe!."
  (:require [app.protocol :as proto]))

(defonce ^:private state
  (atom {:socket    nil
         :status    :disconnected   ; :disconnected | :connecting | :connected
         :pending   {}              ; request-id -> resolve fn  (RPC correlation)
         :listeners {}              ; event-type -> #{handler-fn}  (server pushes)
         :backoff   1000}))

;; ── status subscription (so the UI can show a connection badge) ───────────────

(defonce ^:private status-listeners (atom #{}))

(defn on-status [f] (swap! status-listeners conj f) f)
(defn status [] (:status @state))

(defn- set-status! [s]
  (swap! state assoc :status s)
  (doseq [f @status-listeners] (f s)))

;; ── push subscriptions ────────────────────────────────────────────────────────

(defn subscribe!
  "Register `handler` for a server push `event-type`. Returns an unsubscribe fn.
   handler is called with the message's :data."
  [event-type handler]
  (swap! state update-in [:listeners event-type] (fnil conj #{}) handler)
  (fn unsubscribe []
    (swap! state update-in [:listeners event-type] disj handler)))

(defn- deliver-push! [{:keys [type data]}]
  (doseq [h (get-in @state [:listeners type])]
    (h data)))

;; ── outbound ──────────────────────────────────────────────────────────────────

(defn- raw-send! [msg]
  (let [{:keys [socket status]} @state]
    (if (= status :connected)
      (.send socket (proto/encode msg))
      (js/console.warn "ws not connected; dropped" (pr-str msg)))))

(defn send!
  "Fire-and-forget event to the server."
  [type data]
  (raw-send! (proto/event type data)))

(defn request!
  "Send a request and return a js/Promise that resolves with the response :data
   when the server replies with a matching :reply-to. Rejects on timeout."
  ([type data] (request! type data 10000))
  ([type data timeout-ms]
   (js/Promise.
    (fn [resolve reject]
      (let [id (proto/new-id)]
        (swap! state assoc-in [:pending id] resolve)
        (js/setTimeout
         (fn []
           (when (get-in @state [:pending id])
             (swap! state update :pending dissoc id)
             (reject (js/Error. "request timed out"))))
         timeout-ms)
        (raw-send! (proto/request type data id)))))))

;; ── inbound ───────────────────────────────────────────────────────────────────

(defn- on-message [event]
  (let [msg (proto/decode (.-data event))]
    (if (proto/response? msg)
      ;; RPC response: resolve the waiting promise keyed by :reply-to
      (when-let [resolve (get-in @state [:pending (:reply-to msg)])]
        (swap! state update :pending dissoc (:reply-to msg))
        (resolve (:data msg)))
      ;; otherwise it's a server push
      (deliver-push! msg))))

;; ── connection lifecycle + reconnect ──────────────────────────────────────────

(defn- ws-url []
  (let [loc js/window.location
        scheme (if (= "https:" (.-protocol loc)) "wss" "ws")]
    (str scheme "://" (.-host loc) "/chsk")))

(declare connect!)

(defn- schedule-reconnect! []
  (let [delay (min (:backoff @state) 16000)]
    (set-status! :disconnected)
    (js/console.log (str "ws reconnecting in " delay "ms"))
    (js/setTimeout connect! delay)
    (swap! state update :backoff #(* 2 (or % 1000)))))

(defn connect! []
  (when (not= :connected (:status @state))
    (set-status! :connecting)
    (let [socket (js/WebSocket. (ws-url))]
      (swap! state assoc :socket socket)
      (set! (.-onopen socket)
            (fn [_]
              (swap! state assoc :backoff 1000)
              (set-status! :connected)))
      (set! (.-onmessage socket) on-message)
      (set! (.-onclose socket)  (fn [_] (schedule-reconnect!)))
      (set! (.-onerror socket)  (fn [_] (.close socket))))))
