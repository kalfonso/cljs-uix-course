(ns user
  "Loaded automatically when you start a REPL with the :dev alias.
   Typical loop:  (go)  ... edit ...  (reset)"
  (:require [app.server :as server]))

(defn go []
  (server/start!)
  (println "Server up on http://localhost:3000"))

(defn stop []
  (server/stop!)
  (println "Server stopped"))

(defn reset []
  (server/restart!)
  (println "Server restarted"))

(comment
  (go)
  (reset)
  ;; inspect live state:
  (count @app.ws/clients)
  @app.ws/history
  (stop))
