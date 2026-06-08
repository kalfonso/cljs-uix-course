# 04 · The backend: Slipway & Jetty 12

> Files for this lesson: `src/app/server.clj`, `src/app/handler.clj`, `deps.edn`.

## What Slipway is (and isn't)

[Slipway](https://github.com/factorhouse/slipway) is Factor House's thin Clojure
companion to **embedded Jetty 12.1**. It powers their commercial product (Kpow), a
websocket-served SPA, so it's battle-tested for exactly our use case.

Its defining design choice, in their words: **Slipway models Jetty rather than
exposing a simplified DSL.** Configuration namespaces map directly onto Jetty's
domain objects. The upside: you get *all* of Jetty's capability and the Jetty docs
apply directly. The "cost": you should be willing to peek at Jetty concepts. For a
course that wants you to understand the stack, that's a feature.

We use the `io.factorhouse/slipway-jetty12` artifact (version `2.0.6`), which
brings Clojure 1.12, Jetty 12.1.10's server/session/security/compression modules,
**and** Jetty's native WebSocket modules (`jetty-websocket-jetty-api` and
`jetty-websocket-jetty-server`) transitively. That last point matters: we don't
add any WebSocket dependency ourselves — Slipway already carries Jetty's native
one.

> Note: Slipway also depends on `com.taoensso/sente` and ships a `slipway.sente`
> namespace, because Sente is *one* supported option. We do **not** use it. Our
> WebSocket code (lesson 05) talks to Jetty's native API directly. Sente riding
> along as an unused transitive jar is not "using an external WebSocket library" —
> we never call it.

## Configuration is just namespaced maps

Slipway takes a single map of **namespaced keywords**. Each namespace corresponds
to a Jetty domain model and can be reasoned about independently. The `#::ns{...}`
reader syntax expands keys into that namespace:

```clojure
(require '[slipway.connector.http :as http])

#::http{:port 3000}
;; reads as
{:slipway.connector.http/port 3000}
```

So `app.server/config` is:

```clojure
(def config
  #::server{:handler    ::native
            :connectors [#::http{:port 3000}]})
```

which is `{:slipway.server/handler :app.server/native
           :slipway.server/connectors [{:slipway.connector.http/port 3000}]}`.

The relevant config namespaces you'll meet: `:slipway.server` (connectors,
thread-pool, error-handler, **handler**), `:slipway.connector.http` /
`.https` (per-connector settings), `:slipway.session` (cookies),
`:slipway.security` (auth), `:slipway.websockets` (WS tuning), and `:slipway`
(top-level `:join?`).

## How `slipway/start` builds a server

The core entry point is tiny. Conceptually (matching the 2.0.6 source):

```clojure
(defn start [ring-handler opts]
  (let [server        (server/create-server opts)            ; connectors, pools
        login-service (security/login-service opts)          ; nil if no auth
        handler       (server/handler server ring-handler login-service opts)]
    (.setHandler server handler)
    (.start server)
    server))
```

Three steps: create the Jetty `Server` with its connectors, build the **handler
chain**, attach it, start. `server/handler` is the interesting part.

## The handler chain is a multimethod

`slipway.server/handler` is a Clojure **multimethod** dispatched on the
`:slipway.server/handler` key in your config:

```clojure
(defmulti handler (fn [_server _ring-handler _login-service opts]
                    (:slipway.server/handler opts)))
```

Slipway ships a `:default` implementation that nests Jetty handlers like this
(auth and compression are present only when configured):

```
ContextHandler
  └─ (CompressionHandler)
       └─ (SecurityHandler → SessionHandler)        ; if you configure auth
            └─ WebSocketUpgradeHandler               ; Slipway's, wired to Sente
                 └─ SyncHandler(ring-handler)        ; ordinary HTTP
```

Because the WebSocket wiring in the `:default` handler is bound to Slipway's Sente
hook, and we want **raw Jetty WebSockets**, we register our **own** handler
implementation. That's the whole reason `app.server` exists.

## Our `::native` handler

```clojure
(defmethod server/handler ::native
  [^Server jetty-server ring-handler _login-service opts]
  (let [context-handler (doto (ContextHandler.)
                          (.setContextPath "/")
                          (.setAllowNullPathInContext true))
        sync-handler    (SyncHandler. ring-handler ws-path)         ; HTTP
        ws-handler      (doto (ws/upgrade-handler jetty-server context-handler ws-path)
                          (.setHandler ^Handler sync-handler))       ; WS wraps HTTP
        session-handler (doto (session/handler opts)
                          (.setHandler ^Handler ws-handler))]        ; cookies
    (.setHandler context-handler ^Handler session-handler)
    context-handler))
```

Read it inside-out, because that's the order a request flows through:

1. A request enters the **`ContextHandler`** (context path `/`).
2. It passes through the **`SessionHandler`** (Slipway's `session/handler`), which
   manages the `JSESSIONID` cookie. We get this from Slipway so sessions behave
   exactly as the rest of Slipway expects.
3. It reaches our **`WebSocketUpgradeHandler`** (built in `app.ws`, lesson 05). If
   the request is a WebSocket upgrade for `/chsk`, this handler takes it. Otherwise
   it falls through to its wrapped handler…
4. …the **`SyncHandler`**, a small Jetty handler Slipway provides that runs an
   ordinary Ring handler synchronously. We pass it `app.handler/handler`. Its
   second argument is the WS path-spec (`"/chsk"`): if a *non-upgrade* request
   somehow reaches `/chsk`, `SyncHandler` answers `400` rather than serving the SPA
   there.

We deliberately reuse Slipway's `SyncHandler` and `session/handler` — we're not
re-implementing Jetty, just swapping the one piece (WebSocket creation) we want to
own. We skipped the security and compression handlers for clarity; lesson 09 shows
where they'd slot in.

## The Ring HTTP handler

Non-WebSocket traffic is handled by `app.handler`, a perfectly ordinary Ring
handler built with reitit-ring:

```clojure
(def handler
  (ring/ring-handler
   (ring/router
    [["/"       {:get index}]                ; serve index.html (the SPA shell)
     ["/health" {:get (fn [_] {:status 200 :body "ok"})}]])
   (ring/routes
    (ring/create-resource-handler {:path "/" :root "public"})  ; /js, /css
    (ring/create-default-handler))))                           ; 404
```

Slipway converts the incoming Jetty request into a Ring request map and turns your
Ring response map back into a Jetty response, so everything you know about Ring
applies. The only routes we need: the SPA shell at `/`, static assets from
`resources/public`, and a health check.

## Lifecycle from the REPL

`app.server` keeps the running `Server` in an atom and exposes
`start!` / `stop!` / `restart!`, which `dev/user.clj` wraps as `(go)` / `(stop)` /
`(reset)`. `-main` starts with `:slipway/join? true` so a production `java -jar`
process blocks instead of exiting.

Now that the server and its handler chain make sense, we can zoom into the one
handler we wrote ourselves.

Next: **05 · Native Jetty WebSockets.**
