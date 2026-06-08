(ns app.protocol
  "THE shared contract between the Clojure backend and the ClojureScript frontend.

   This is a .cljc file: it is compiled BOTH by Clojure (JVM, server) and by
   ClojureScript (browser, client). Because both sides read the exact same
   message constructors, schemas and (de)serialization code, the wire protocol
   can never drift between front and back end. That is the whole point of doing
   full-stack Clojure.

   ── The envelope ────────────────────────────────────────────────────────────
   Every message on the wire is ONE map with this shape:

       {:type    <keyword>     ; what happened / what is wanted, e.g. :chat/send
        :data    <any-edn>     ; the payload
        :id      <uuid|nil>    ; correlation id, present only for request/response
        :reply-to <uuid|nil>}  ; set on a response, echoes the request's :id

   Three interaction patterns are expressed with that one envelope:

     1. Fire-and-forget event   - :type + :data, no :id.        (either direction)
     2. Request / response (RPC) - client sends :id; server answers with the SAME
                                   value in :reply-to.            (client -> server)
     3. Server push / broadcast  - server-initiated event, no :id. (server -> client)

   ── The wire format ─────────────────────────────────────────────────────────
   We serialize the envelope with Transit-JSON. Transit round-trips real Clojure
   values (keywords, sets, instants, nested maps) across the CLJ<->CLJS boundary
   with no manual conversion, which is exactly what we want. The Jetty WebSocket
   only ever sees a JSON string; Transit is just how we fill that string."
  (:require [cognitect.transit :as transit]
            #?(:clj [malli.core :as m])
            #?(:clj [malli.error :as me]))
  #?(:clj (:import (java.io ByteArrayInputStream ByteArrayOutputStream))))

;; ─────────────────────────────────────────────────────────────────────────────
;; 1. Envelope constructors
;; ─────────────────────────────────────────────────────────────────────────────

(defn event
  "A fire-and-forget event (no correlation id)."
  [type data]
  {:type type :data data})

(defn request
  "A request that expects a matching response. `id` correlates the two; generate
   it with `new-id` on the calling side."
  [type data id]
  {:type type :data data :id id})

(defn response
  "A response to `req`. Echoes the request's :id into :reply-to so the caller can
   match it to the promise it is waiting on."
  [req type data]
  {:type type :data data :reply-to (:id req)})

(defn new-id []
  #?(:clj (java.util.UUID/randomUUID)
     :cljs (random-uuid)))

(defn response? [msg] (some? (:reply-to msg)))

;; ─────────────────────────────────────────────────────────────────────────────
;; 2. The catalogue of message types (single source of truth)
;;    Documenting every type here keeps both ends honest.
;; ─────────────────────────────────────────────────────────────────────────────

(def message-types
  "type -> human description + direction. C=client S=server."
  {:chat/send       {:dir "C->S (request)"  :doc "Post a chat message; expects :chat/ack."}
   :chat/ack        {:dir "S->C (response)" :doc "Server accepted a :chat/send."}
   :chat/new        {:dir "S->C (push)"     :doc "A new message to broadcast to everyone."}
   :chat/history    {:dir "S->C (push)"     :doc "Recent messages, replayed to a client on connect."}
   :presence/update {:dir "S->C (push)"     :doc "How many clients are currently connected."}
   :error           {:dir "S->C"            :doc "Something went wrong; :data is {:message ...}."}})

;; ─────────────────────────────────────────────────────────────────────────────
;; 3. Schemas (Malli). Schemas live with the protocol so both ends agree on the
;;    SHAPE of payloads, not just the type keyword. On the server we validate
;;    every inbound message before acting on it (see app.ws).
;; ─────────────────────────────────────────────────────────────────────────────

#?(:clj
   (def ChatMessage
     [:map
      [:id :uuid]
      [:author [:string {:min 1 :max 40}]]
      [:text   [:string {:min 1 :max 500}]]
      [:ts inst?]]))

#?(:clj
   (def registry
     "type-keyword -> Malli schema for that message's :data payload.
      Inbound types we don't trust get validated; everything else is open."
     {:chat/send [:map
                  [:author [:string {:min 1 :max 40}]]
                  [:text   [:string {:min 1 :max 500}]]]}))

#?(:clj
   (defn validate
     "Returns nil if `msg` is structurally valid, or a human-readable error map.
      Only inbound (client->server) types in `registry` are checked."
     [{:keys [type data] :as _msg}]
     (when-let [schema (get registry type)]
       (when-not (m/validate schema data)
         {:type type
          :errors (me/humanize (m/explain schema data))}))))

;; ─────────────────────────────────────────────────────────────────────────────
;; 4. Transit (de)serialization - the ONLY code that touches the wire string.
;;    Reader conditionals give us one API (`encode`/`decode`) with a JVM impl and
;;    a browser impl.
;; ─────────────────────────────────────────────────────────────────────────────

#?(:clj
   (defn encode ^String [data]
     (let [out (ByteArrayOutputStream. 2048)]
       (transit/write (transit/writer out :json) data)
       (.toString out "UTF-8")))

   :cljs
   (defn encode [data]
     (transit/write (transit/writer :json) data)))

#?(:clj
   (defn decode [^String s]
     (transit/read (transit/reader (ByteArrayInputStream. (.getBytes s "UTF-8")) :json)))

   :cljs
   (defn decode [s]
     (transit/read (transit/reader :json) s)))
