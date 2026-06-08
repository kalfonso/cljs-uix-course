# 02 · UIx & React

React is a supporting technology here, not the focus — so this lesson teaches
exactly enough UIx to build the chat UI and no more. UIx is a thin, modern
ClojureScript wrapper over React: real React function components, real hooks,
Clojure data as props.

> Files for this lesson: `src/app/ui.cljs`, `src/app/client.cljs`.

## Why UIx (vs Reagent)

You chose UIx, which is the modern choice. The key difference from the older,
very popular Reagent:

- **Reagent** has its own reactive atom system (`r/atom`) and re-render model that
  predates React hooks. It's batteries-included but its model is a layer on top of
  React.
- **UIx** is a *thin* wrapper: a UIx component compiles to a plain React function
  component, and you use React's own hooks (`useState`, `useEffect`, …) directly.
  If you know modern React, you know UIx. Interop with the npm React ecosystem is
  first-class.

For learning React concepts that transfer to any React job, UIx is ideal because
there's almost no abstraction between you and React.

## The two macros: `defui` and `$`

```clojure
(ns app.ui
  (:require [uix.core :as uix :refer [defui $]]))

(defui greeting [{:keys [name]}]      ; a component takes ONE props map
  ($ :h1 {:class "text-xl"} "Hello, " name))
```

- **`defui`** defines a component. It receives a single **props map** and returns
  an element. Destructure the props in the arg vector: `[{:keys [name]}]`.
- **`$`** creates an element. `($ tag-or-component props & children)`:

```clojure
($ :div {:class "p-4"} child1 child2)      ; a DOM element
($ greeting {:name "Ada"})                  ; a component, props as a map
($ :button {:on-click f} "Send")            ; event handler prop
```

DOM attributes are kebab-case keywords: `:on-click`, `:class`, `:on-change`. UIx
translates them to React's camelCase for you.

## Hooks: state and effects

UIx exposes React's hooks. The two you need:

### `use-state`

```clojure
(let [[value set-value] (uix/use-state initial)]
  ...
  (set-value new-value)             ; replace
  (set-value (fn [old] (inc old)))) ; functional update
```

Identical to React's `useState`: returns a `[value setter]` pair. The setter is
**stable across renders** (same identity every time), which is why it's safe to
capture inside a subscription callback — a detail we rely on in `app.ui/chat`.

### `use-effect`

```clojure
(uix/use-effect
  (fn []
    ;; runs after render
    (do-setup)
    (fn []                ;; optional cleanup, runs on unmount / before re-run
      (do-teardown)))
  [deps])                 ;; re-run when any dep changes; [] = run once on mount
```

We use a single `use-effect` with `[]` deps to **connect the WebSocket once** and
register push subscriptions, returning a cleanup that unsubscribes. This is the
canonical place to wire up external systems (sockets, timers, event listeners) in
React.

> **Rules of hooks** (same as React): call hooks only at the top level of a
> component, never inside conditionals or loops, and always in the same order.

## Rendering lists

```clojure
(for [m messages]
  ($ message-row (assoc m :key (str (:id m)))))
```

Like React, each item in a list needs a stable, unique `:key`. We put it in the
props map passed to `$`. Use a real identity (the message's uuid), not the array
index.

## Mounting the app

`app.client` creates a React root and renders the top component into the
`#app` div from `index.html`:

```clojure
(ns app.client
  (:require [app.ui :as ui]
            [uix.core :refer [$]]
            [uix.dom :as dom]))

(defonce root (dom/create-root (js/document.getElementById "app")))

(defn render [] (dom/render-root ($ ui/chat) root))

(defn ^:export init []    (render))   ; shadow calls this once on load
(defn ^:export refresh [] (render))   ; ...and this after every hot reload
```

`defonce` ensures the root is created once even as the namespace reloads during
development — re-creating a React root on every hot reload would throw.

## Reading `app.ui/chat`

Open `src/app/ui.cljs` now and read `chat` top to bottom with the above in mind:

1. Five `use-state` cells: `messages`, `presence`, `status`, `author`, `text`.
2. One `use-effect` that subscribes to the three server-push types and calls
   `ws/connect!`, returning a cleanup.
3. A `submit` closure that does an RPC (`ws/request!`) and clears the input on the
   `.then`.
4. The returned tree: a header (title + presence + connection badge), a scrolling
   message list, and a composer form.

Notice the UI **never** touches a raw WebSocket. It calls `ws/subscribe!`,
`ws/request!`, `ws/connect!`, `ws/on-status`. That separation — dumb UI, smart
transport module — is what keeps the React layer small. The transport is lesson
07.

## Interop with npm React components (FYI)

Because UIx is thin, using a third-party React component is direct:

```clojure
(ns app.ui (:require ["react-select" :default Select]))
($ Select {:options (clj->js [...]) :on-change f})
```

shadow-cljs resolves the `"react-select"` string against npm. You don't need this
for the chat app, but it's why UIx + shadow-cljs is a strong combination: the
entire React ecosystem is one `npm install` away.

Next: **03 · Tailwind CSS.**
