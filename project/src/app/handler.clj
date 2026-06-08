(ns app.handler
  "Plain HTTP routes. This handler serves the SPA shell (index.html) and the
   static assets (compiled JS, Tailwind CSS). It does NOT deal with WebSockets -
   the upgrade at /chsk is intercepted earlier in the chain by app.ws.

   Slipway hands us a normal Ring request map and turns whatever Ring response we
   return back into a Jetty response, so this is ordinary Ring code."
  (:require [reitit.ring :as ring]
            [ring.util.response :as resp]))

(defn- index [_request]
  (-> (resp/resource-response "public/index.html")
      (resp/content-type "text/html")))

(def handler
  (ring/ring-handler
   (ring/router
    [["/"       {:get index}]
     ["/health" {:get (fn [_] {:status 200 :body "ok"})}]])
   ;; Fallthrough: serve /js/*, /css/* from resources/public, else 404.
   (ring/routes
    (ring/create-resource-handler {:path "/" :root "public"})
    (ring/create-default-handler))))
