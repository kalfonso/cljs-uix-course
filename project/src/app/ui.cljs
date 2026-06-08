(ns app.ui
  "UIx (modern React) components. UIx is a thin wrapper over React function
   components + hooks: `defui` defines a component, `$` creates elements, and
   `uix/use-state` / `uix/use-effect` are the React hooks you already know.

   Styling is Tailwind utility classes passed as :class strings."
  (:require [app.ws-client :as ws]
            [uix.core :as uix :refer [defui $]]))

(defui connection-badge [{:keys [status]}]
  (let [[label color] (case status
                        :connected  ["connected"   "bg-green-500"]
                        :connecting ["connecting…" "bg-amber-500"]
                        ["disconnected" "bg-red-500"])]
    ($ :span {:class "inline-flex items-center gap-2 text-xs font-medium text-slate-500"}
       ($ :span {:class (str "h-2 w-2 rounded-full " color)})
       label)))

(defui message-row [{:keys [author text]}]
  ($ :div {:class "rounded-lg bg-white px-3 py-2 shadow-sm"}
     ($ :span {:class "mr-2 font-semibold text-indigo-600"} author)
     ($ :span {:class "text-slate-700"} text)))

(defui composer [{:keys [author on-author text on-text on-submit disabled]}]
  ($ :form {:class "flex gap-2"
            :on-submit (fn [e] (.preventDefault e) (on-submit))}
     ($ :input {:class "w-32 rounded-md border border-slate-300 px-2 py-1 text-sm"
                :placeholder "name"
                :value author
                :on-change (fn [e] (on-author (.. e -target -value)))})
     ($ :input {:class "flex-1 rounded-md border border-slate-300 px-3 py-1 text-sm"
                :placeholder "message…"
                :value text
                :on-change (fn [e] (on-text (.. e -target -value)))})
     ($ :button {:class    "rounded-md bg-indigo-600 px-4 py-1 text-sm font-medium text-white
                            hover:bg-indigo-700 disabled:opacity-40"
                 :type     "submit"
                 :disabled disabled}
        "Send")))

(defui chat [_]
  (let [[messages set-messages] (uix/use-state [])
        [presence set-presence] (uix/use-state 0)
        [status   set-status]   (uix/use-state (ws/status))
        [author   set-author]   (uix/use-state "")
        [text     set-text]     (uix/use-state "")]

    ;; Wire the WebSocket up once, on mount. The cleanup fn tears the
    ;; subscriptions down if the component ever unmounts.
    (uix/use-effect
     (fn []
       (ws/on-status set-status)
       (let [unsubs [(ws/subscribe! :chat/history  (fn [msgs] (set-messages (vec msgs))))
                     (ws/subscribe! :chat/new      (fn [m]    (set-messages #(conj % m))))
                     (ws/subscribe! :presence/update (fn [d]  (set-presence (:count d))))]]
         (ws/connect!)
         (fn [] (doseq [u unsubs] (u)))))
     [])

    (let [submit (fn []
                   (when (and (seq author) (seq text))
                     ;; RPC: we await the server's :chat/ack just to demonstrate
                     ;; request/response. The new message itself arrives via the
                     ;; :chat/new broadcast, so we don't append it locally.
                     (-> (ws/request! :chat/send {:author author :text text})
                         (.then  (fn [_ack] (set-text "")))
                         (.catch (fn [err] (js/console.error "send failed" err))))))]
      ($ :div {:class "mx-auto mt-10 flex h-[36rem] w-full max-w-xl flex-col
                       overflow-hidden rounded-2xl border border-slate-200 bg-slate-50 shadow"}
         ($ :header {:class "flex items-center justify-between border-b border-slate-200 bg-white px-4 py-3"}
            ($ :div
               ($ :h1 {:class "text-base font-semibold text-slate-800"} "Realtime Chat")
               ($ :p {:class "text-xs text-slate-400"} (str presence " online")))
            ($ connection-badge {:status status}))
         ($ :div {:class "flex-1 space-y-2 overflow-y-auto p-4"}
            (if (seq messages)
              (for [m messages]
                ($ message-row {:key    (str (:id m))
                                :author (:author m)
                                :text   (:text m)}))
              ($ :p {:class "mt-8 text-center text-sm text-slate-400"}
                 "No messages yet — say hello.")))
         ($ :footer {:class "border-t border-slate-200 bg-white p-3"}
            ($ composer {:author    author
                         :on-author set-author
                         :text      text
                         :on-text   set-text
                         :on-submit submit
                         :disabled  (not= status :connected)}))))))
