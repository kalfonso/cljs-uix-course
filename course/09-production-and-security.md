# 09 · Production & security

The base app is intentionally open so the moving parts stay visible. This lesson
is the checklist for taking it to production. Everything here builds on the
handshake hook and the Slipway config namespaces you've already met.

## 1. Authorize the handshake (Origin + CSRF)

The most important security fact about WebSockets: **the browser's same-origin
policy does not apply to them.** Any website a victim visits can open a
`ws://your-host/chsk` to your server, and the browser will attach the victim's
cookies. This is **Cross-Site WebSocket Hijacking**. You must defend it yourself,
during the handshake — which is exactly why our `creator` runs an `authorized?`
check on the upgrade request before returning an endpoint.

Two layered defences, both implemented in `app.ws/authorized?`:

**Check the `Origin` header against an allowlist.**

```clojure
(def allowed-origins #{"https://app.example.com"})

(defn- authorized? [ring-request]
  (let [origin (get-in ring-request [:headers "origin"])]
    (contains? allowed-origins origin)))
```

The `Origin` header is set by the browser and cannot be forged by page JavaScript,
so an allowlist stops the cross-site attack at the door. (This is precisely the
check Slipway's own WebSocket tests exercise — a mismatched, wrong-scheme, or
wrong-port origin is rejected.)

**Require a CSRF token tied to the session.** Render a per-session token into the
page (e.g. a `<meta>` tag or a bootstrap call), have the client send it as a query
param on the socket URL (`/chsk?csrf-token=…`), and verify it in `authorized?`
against the value stored in the Jetty session:

```clojure
(defn- authorized? [ring-request]
  (and (origin-ok? ring-request)
       (= (get-in ring-request [:params "csrf-token"])
          (get-in ring-request [:session :csrf-token]))))
```

Reject with the `403` path we already wrote. Origin + CSRF together is the
standard defence.

## 2. Authenticate users

For real auth, let Slipway do what it's best at. Slipway has first-class support
for Jetty's `SecurityHandler` via the `:slipway.security` config — form auth, basic
auth, and JAAS login modules (Hash file, LDAP). In our `::native` handler we
skipped the security handler for clarity; to add it, build Slipway's
`security/handler` and nest it between the session handler and the WebSocket
handler, mirroring Slipway's `:default` chain:

```
SessionHandler → SecurityHandler → WebSocketUpgradeHandler → SyncHandler
```

Then the upgrade request arrives already authenticated, and `authorized?` can read
the logged-in user from the request. The Slipway README's JAAS section has working
`jaas.config` examples for hash and LDAP realms.

## 3. Use HTTPS / WSS

In production, terminate TLS. Add an HTTPS connector via `:slipway.connector.https`
(keystore, truststore, protocols, ciphers — all the Jetty knobs are exposed):

```clojure
#::server{:connectors [#::https{:port 443
                                :keystore "/etc/ssl/app.p12"
                                :keystore-type "PKCS12"
                                :keystore-password (System/getenv "KEYSTORE_PASSWORD")}]}
```

The client needs no change: `ws-url` already picks `wss://` when the page is served
over `https://`. If you terminate TLS at a load balancer/reverse proxy instead, set
`:slipway.connector.http/http-forwarded? true` so Jetty honours `X-Forwarded-*`
headers and your `Origin`/scheme checks see the real client values.

## 4. Tune the WebSocket limits

The container settings in `app.ws/upgrade-handler` are your safety limits. In
production, set them deliberately (these map onto the `:slipway.websockets` config
keys too):

- **`setMaxTextMessageSize`** — cap inbound message size. The default is 64 KB; an
  unbounded limit is a memory-exhaustion vector. Size it to your largest legitimate
  message.
- **`setIdleTimeout`** — close connections idle beyond this. Pair it with an
  application heartbeat (capstone exercise 6) so genuinely-idle clients are pruned
  but active ones with quiet periods aren't.
- **`setMaxFrameSize` / `setOutputBufferSize`** — bound framing and buffering.

## 5. Backpressure: when a client can't keep up

We send with `Callback/NOOP`, i.e. fire-and-forget. That's fine for a chat app, but
if you broadcast faster than a slow client can receive, Jetty's outgoing buffer
grows unbounded. For high-throughput pushes:

- Replace `Callback/NOOP` with a real `Callback` and only send the next frame after
  the previous one completes (a per-session send queue).
- Or use the **non-`AutoDemanding`** listener and manage `.demand` yourself to apply
  backpressure on reads.
- Cap or coalesce per-session queues and drop/`.close` clients that fall too far
  behind. For presence-style state, send the *latest* value rather than every
  intermediate one.

## 6. Scaling beyond one server

Our `clients` and `history` atoms are **per-JVM**. Two server instances behind a
load balancer won't see each other's connections, so a broadcast only reaches the
clients on the same node. To scale horizontally:

- Put a **pub/sub backbone** between nodes (Redis pub/sub, NATS, Kafka, Postgres
  `LISTEN/NOTIFY`). On a local event, publish to the bus; each node subscribes and
  re-broadcasts to *its* local sessions.
- Move shared state (history, presence) into a store all nodes can read.
- Use **sticky sessions** at the load balancer so a client's reconnects land on a
  node consistently (or make nodes fully stateless via the bus).

The protocol doesn't change at all — only `broadcast!` grows a "publish to bus"
step. That's the layering paying off again.

## 7. Production builds & ops

- **Frontend:** `npm run release:cljs` (advanced-optimized, minified JS) and
  `npm run release:css` (purged, minified Tailwind). Serve the outputs as static
  assets; consider fingerprinting filenames for cache-busting.
- **Backend:** build an uberjar (e.g. with `tools.build` or `depstar`) and run
  `java -jar app.jar`, which calls `app.server/-main` with `:slipway/join? true`.
- **Observability:** log connection open/close and error rates; gauge
  `(count @app.ws/clients)`; watch idle-timeout and max-message rejections. Jetty
  exposes plenty of metrics if you wire up a stats handler.
- **Graceful shutdown:** on SIGTERM, stop accepting upgrades, broadcast a
  `:server/shutdown` so clients can show a banner, then `slipway/stop`. Clients
  will reconnect to a healthy node via backoff.

## Security checklist

- [ ] `Origin` allowlist enforced on the handshake.
- [ ] Session-bound CSRF token verified on the handshake.
- [ ] Authentication via Slipway `SecurityHandler` (form/basic/JAAS).
- [ ] TLS everywhere; `http-forwarded?` set if behind a proxy.
- [ ] `maxTextMessageSize` and `idleTimeout` bounded.
- [ ] **Every inbound message validated** against a schema before use (we do this).
- [ ] Authorization checks *inside* `handle` for actions (delete/edit/admin).
- [ ] No secrets or internal errors leaked in `:error` payloads.
- [ ] Rate-limit per session (messages/sec) to blunt floods.

## You've finished

You now have a complete mental model of full-stack ClojureScript over native Jetty
WebSockets: the CLJS toolchain and language deltas, a thin React layer with UIx,
utility styling with Tailwind, Slipway's faithful Jetty modelling, the raw Jetty
WebSocket API, and — most importantly — a principled way to model the data flowing
between the two ends. Extend it with the capstone exercises, then build your own.
