(ns app.ws
  "The WebSocket layer, built directly on Jetty 12's NATIVE WebSocket API.

   No Sente. No other WebSocket library. The only types we touch come from the
   `jetty-websocket-jetty-api` / `jetty-websocket-jetty-server` jars that Slipway
   already pulls in:

     org.eclipse.jetty.websocket.api.Session                    - a live connection
     org.eclipse.jetty.websocket.api.Session$Listener$AutoDemanding - our endpoint
     org.eclipse.jetty.websocket.api.Callback                   - send/close callback
     org.eclipse.jetty.websocket.server.WebSocketCreator        - accepts/rejects the upgrade
     org.eclipse.jetty.websocket.server.WebSocketUpgradeHandler - routes /chsk to us

   This namespace exposes `upgrade-handler`, which app.server splices into the
   Slipway handler chain (see app.server/handler defmethod ::native).

   The shape of the listener and creator below mirrors Slipway's own
   slipway.websockets namespace - we are using exactly the building blocks Slipway
   itself uses, just wired for our own message protocol instead of Sente's."
  (:require [app.protocol :as proto]
            [clojure.tools.logging :as log]
            [slipway.request :as request]
            [slipway.response :as response])
  (:import (java.nio ByteBuffer)
           (java.time Duration)
           (java.util Date)
           (org.eclipse.jetty.server Server)
           (org.eclipse.jetty.server.handler ContextHandler)
           (org.eclipse.jetty.websocket.api Callback Session Session$Listener$AutoDemanding)
           (org.eclipse.jetty.websocket.server WebSocketCreator WebSocketUpgradeHandler)))

;; ─────────────────────────────────────────────────────────────────────────────
;; Connection registry + outbound helpers
;; ─────────────────────────────────────────────────────────────────────────────

(defonce ^{:doc "session -> {:client-id ...}. A Jetty Session has identity
                 equality, so it works fine as a map key."}
  clients (atom {}))

(defonce ^{:doc "Last N chat messages, replayed to newcomers on connect."}
  history (atom []))

(defn- now [] (Date.))

(defn send!
  "Serialize a protocol message map and push it down one WebSocket session.
   `Callback/NOOP` means we don't care about per-send completion here."
  [^Session session msg]
  (when (.isOpen session)
    (.sendText session (proto/encode msg) Callback/NOOP)))

(defn broadcast!
  "Send a protocol message to every connected client (a server push)."
  [msg]
  (doseq [^Session session (keys @clients)]
    (send! session msg)))

(defn- presence-msg []
  (proto/event :presence/update {:count (count @clients)}))

;; ─────────────────────────────────────────────────────────────────────────────
;; Message dispatch - one multimethod keyed on the envelope :type
;; ─────────────────────────────────────────────────────────────────────────────

(defmulti handle
  "Handle a decoded, validated inbound message. Dispatches on (:type msg)."
  (fn [_session msg] (:type msg)))

(defmethod handle :chat/send
  [^Session session {:keys [data] :as msg}]
  (let [chat {:id     (proto/new-id)
              :author (:author data)
              :text   (:text data)
              :ts     (now)}]
    ;; keep a short history (capped at 50)
    (swap! history (fn [h] (->> (conj h chat) (take-last 50) vec)))
    ;; 1. RPC reply: acknowledge directly to the sender, echoing their :id
    (send! session (proto/response msg :chat/ack {:id (:id chat)}))
    ;; 2. Push: fan the new message out to everyone (including the sender)
    (broadcast! (proto/event :chat/new chat))))

(defmethod handle :default
  [^Session session msg]
  (log/warn "no handler for message type" (:type msg))
  (send! session (proto/event :error {:message (str "unknown message type: " (:type msg))})))

(defn- on-text
  "Every inbound text frame: decode -> validate against the protocol schema ->
   dispatch. Invalid messages are rejected with an :error reply, never acted on."
  [^Session session ^String text]
  (try
    (let [msg (proto/decode text)]
      (if-let [err (proto/validate msg)]
        (do (log/warn "rejected invalid message" err)
            (send! session (proto/event :error {:message "invalid message"
                                                :details (:errors err)})))
        (handle session msg)))
    (catch Throwable t
      (log/error t "failed to process inbound frame")
      (send! session (proto/event :error {:message "could not parse message"})))))

(defn- on-open [^Session session]
  (swap! clients assoc session {:client-id (str (proto/new-id))})
  (log/info "client connected, total" (count @clients))
  ;; replay history to the newcomer, then tell everyone about the new count
  (send! session (proto/event :chat/history @history))
  (broadcast! (presence-msg)))

(defn- on-close [^Session session status _reason]
  (swap! clients dissoc session)
  (log/info "client disconnected" status "total" (count @clients))
  (broadcast! (presence-msg)))

;; ─────────────────────────────────────────────────────────────────────────────
;; Native Jetty endpoint + upgrade wiring
;; ─────────────────────────────────────────────────────────────────────────────

(defn- listener
  "Reify a Jetty WebSocket endpoint. `AutoDemanding` means Jetty automatically
   asks for the next frame after each callback returns, so we don't manage demand
   ourselves. We hold the live Session in an atom captured at open."
  ^Session$Listener$AutoDemanding []
  (let [session (atom nil)]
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
        ;; This protocol is text/Transit only; just acknowledge binary frames.
        (when cb (.succeed cb))))))

(defn- authorized?
  "Handshake authorization hook. Runs on the HTTP request BEFORE the upgrade.
   Return false to reject (we then write a 403 ourselves). For the base example
   we accept everything; course/05 shows Origin + CSRF checks you'd add here."
  [_ring-request]
  true)

(defn- creator
  "A WebSocketCreator decides, per upgrade request, whether to accept the
   connection (return an endpoint object) or reject it (write a response + return
   nil). This is the native Jetty extension point Slipway also builds on."
  ^WebSocketCreator []
  (reify WebSocketCreator
    (createWebSocket [_ req resp cb]
      (let [ring-req (request/request-map req resp)]
        (if (authorized? ring-req)
          (listener)                                  ; accept -> our endpoint
          (do (response/update-response req resp {:status 403 :body "Forbidden"})
              (.succeeded cb)                         ; we handled the response
              nil))))))                               ; nil -> no upgrade

(defn upgrade-handler
  "Build the Jetty WebSocketUpgradeHandler that maps `path-spec` (default /chsk)
   to our creator. app.server inserts this into the Slipway handler chain.

   `WebSocketUpgradeHandler/from` takes the server, the enclosing context handler,
   and a configurator that receives the per-context ServerWebSocketContainer where
   we set limits and register path mappings."
  (^WebSocketUpgradeHandler [^Server server ^ContextHandler ctx]
   (upgrade-handler server ctx "/chsk"))
  (^WebSocketUpgradeHandler [^Server server ^ContextHandler ctx path-spec]
   (WebSocketUpgradeHandler/from
    server ctx
    (fn [container]
      (.setIdleTimeout container (Duration/ofMillis 300000))
      (.setMaxTextMessageSize container 65536)
      (.addMapping container path-spec (creator))))))
