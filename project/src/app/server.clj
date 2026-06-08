(ns app.server
  "Boots the Jetty server via Slipway and splices our native WebSocket upgrade
   handler into Slipway's handler chain.

   How Slipway builds a server (verified against slipway 2.0.6 source):
     slipway/start
       -> server/create-server   (connectors, thread-pool, ...)
       -> server/handler         (a multimethod, dispatched on :slipway.server/handler)
       -> .setHandler + .start

   The built-in :default handler wires WebSockets to Slipway's Sente hook. We want
   raw Jetty WebSockets instead, so we register our OWN handler implementation
   (::native) that reproduces the parts of the default chain we need - a context
   handler, a session handler, our WebSocketUpgradeHandler, and Slipway's
   SyncHandler for ordinary HTTP - and skips the Sente machinery entirely.

     ContextHandler
       └─ SessionHandler            (cookies / JSESSIONID)
            └─ WebSocketUpgradeHandler   (intercepts the /chsk upgrade -> app.ws)
                 └─ SyncHandler          (everything else -> app.handler ring handler)"
  (:require [app.handler :as handler]
            [app.ws :as ws]
            [slipway :as slipway]
            [slipway.connector.http :as http]
            [slipway.server :as server]
            [slipway.session :as session])
  (:import (org.eclipse.jetty.server Handler Server)
           (org.eclipse.jetty.server.handler ContextHandler)
           (slipway.handler SyncHandler)))

(def ws-path "/chsk")

(defmethod server/handler ::native
  [^Server jetty-server ring-handler _login-service opts]
  (let [context-handler (doto (ContextHandler.)
                          (.setContextPath "/")
                          (.setAllowNullPathInContext true))
        ;; SyncHandler runs the Ring handler for non-WebSocket requests. Its
        ;; second arg is the ws path-spec: if a *non-upgrade* request hits /chsk
        ;; it answers 400 instead of falling through to the SPA.
        sync-handler    (SyncHandler. ring-handler ws-path)
        ;; Our native Jetty WebSocket upgrade handler wraps the SyncHandler, so
        ;; upgrade requests at /chsk go to us and everything else flows through.
        ws-handler      (doto (ws/upgrade-handler jetty-server context-handler ws-path)
                          (.setHandler ^Handler sync-handler))
        session-handler (doto (session/handler opts)
                          (.setHandler ^Handler ws-handler))]
    (.setHandler context-handler ^Handler session-handler)
    context-handler))

(defonce ^{:doc "Holds the running Jetty Server (or nil)."} server (atom nil))

(def config
  #::server{:handler    ::native
            :connectors [#::http{:port 3000}]})

(defn start!
  ([] (start! config))
  ([cfg]
   (when-not @server
     (reset! server (slipway/start handler/handler cfg)))
   @server))

(defn stop! []
  (when-let [^Server s @server]
    (slipway/stop s)
    (reset! server nil)))

(defn restart! []
  (stop!)
  (start!))

(defn -main [& _]
  (start! (assoc config :slipway/join? true)))
