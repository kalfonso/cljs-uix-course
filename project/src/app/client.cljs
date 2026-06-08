(ns app.client
  "Frontend entry point. shadow-cljs calls `init` once on load (see
   shadow-cljs.edn :init-fn) and `refresh` after each hot reload."
  (:require [app.ui :as ui]
            [uix.core :refer [$]]
            [uix.dom :as dom]))

(defonce root
  (dom/create-root (js/document.getElementById "app")))

(defn render []
  (dom/render-root ($ ui/chat) root))

(defn ^:export init []
  (render))

(defn ^:export refresh []
  ;; React's root is reused, so hot reload just re-renders.
  (render))
