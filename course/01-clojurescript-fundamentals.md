# 01 · ClojureScript fundamentals (the fast lane)

You already know Clojure, so this lesson is short and surgical: it covers only
what is *different* in ClojureScript. If a construct isn't mentioned here, assume
it works exactly as it does on the JVM — because it almost certainly does.

## The big idea

ClojureScript is Clojure that compiles to JavaScript instead of JVM bytecode.
Same syntax, same immutable data structures, same `defn` / `let` / `->` / `loop`,
same sequence library, same `atom`. The differences are all at the **host
boundary**: where Clojure interops with Java, ClojureScript interops with
JavaScript.

## 1. Host interop: JS instead of Java

| Concept | Clojure (JVM) | ClojureScript (JS) |
|---------|---------------|--------------------|
| Call a method | `(.toUpperCase s)` | `(.toUpperCase s)` — same |
| Access a field | `(.-x point)` | `(.-x point)` — same |
| Static / global | `(System/currentTimeMillis)` | `(js/Date.now)` |
| Construct | `(java.util.Date.)` | `(js/Date.)` |
| Global object | n/a | `js/window`, `js/document`, `js/console` |
| Null | `nil` | `nil` (compiles to JS `null`); JS `undefined` is also `nil`-ish |

The `js/` prefix reaches into the JavaScript global scope. `js/console.log`,
`js/WebSocket`, `js/Promise`, `js/setTimeout` are all just JS globals.

You'll see this in `app.ws_client`:

```clojure
(js/WebSocket. (ws-url))          ; construct a JS WebSocket
(.send socket (proto/encode msg)) ; call its .send method
(set! (.-onopen socket) handler)  ; assign to its .onopen property
(js/setTimeout connect! delay)    ; call a JS global
```

`set!` mutates a JS property — necessary because the browser's `WebSocket` is a
mutable, callback-driven object. That's the host being imperative, not Clojure.

## 2. Converting between CLJS data and JS data

JS objects/arrays are **not** Clojure maps/vectors. When you cross the boundary
you sometimes convert:

```clojure
(clj->js {:a 1 :b [2 3]})  ;; => #js {:a 1 :b #js [2 3]}
(js->clj obj :keywordize-keys true)
```

The good news: **in this project you rarely need either**, because Transit does
the conversion for us at the wire boundary (lesson 06) and UIx accepts Clojure
maps as props directly. `clj->js` is mostly for passing config to raw JS libs.

`#js` is a reader literal for a *shallow* JS object/array: `#js {:x 1}` is a JS
object, `#js [1 2]` is a JS array.

## 3. `atom` works; `ref`/`agent`/STM do not

ClojureScript is single-threaded (one JS event loop), so it has `atom` and
`volatile!` but **no** `ref`, `agent`, `future`, or `dosync`. You won't miss them
on the client — there's no shared-memory concurrency in a browser. We use a single
`atom` to hold client connection state in `app.ws_client`.

## 4. No blocking, ever

There is no `Thread/sleep`, no blocking IO, no `deref` with a timeout that
parks a thread. Everything async is callback- or Promise-based:

```clojure
(js/setTimeout f 1000)              ; instead of (Thread/sleep)
(-> (some-promise) (.then f) (.catch g))
```

Our `request!` returns a `js/Promise`; the UI awaits the server's reply with
`.then`. If you prefer channels, `core.async` works in CLJS too, but Promises are
lighter here.

## 5. Macros are special

Macros run **at compile time**, which for CLJS means they run in *Clojure on the
JVM* while compiling your CLJS. The practical rule: a namespace that defines
macros is a `.clj` (or `.cljc`) file, and CLJS code uses them with
`(:require-macros ...)` or, more commonly, a normal `:require` that shadow-cljs
resolves automatically. UIx's `defui` and `$` are macros — you just `:refer` them
and use them; the machinery is handled for you.

## 6. Reader conditionals in `.cljc`

This is the one piece of genuinely new syntax you must know, because the protocol
depends on it. In a `.cljc` file, `#?(...)` picks code per platform:

```clojure
#?(:clj  (java.util.UUID/randomUUID)
   :cljs (random-uuid))
```

`#?@` splices a sequence. You'll see both in `app.protocol`. The compiler keeps
only the branch for the platform it's currently compiling for, so the JVM never
sees browser code and vice versa.

## 7. `println` → the browser console

`println` and `prn` write to the JS console. `js/console.log`,
`js/console.warn`, `js/console.error` are also available when you want the
browser's native logging (with object inspection).

## Mental checklist before lesson 02

- Same language, different host. ✔
- `js/` reaches JS globals; `.-prop` reads, `set!` writes. ✔
- `atom` yes; refs/agents/threads no. ✔
- Async is Promises/callbacks, never blocking. ✔
- `.cljc` + `#?(:clj ... :cljs ...)` is how one file serves both sides. ✔

That's the whole adjustment. Everything else is the Clojure you already know.

Next: **02 · UIx & React.**
