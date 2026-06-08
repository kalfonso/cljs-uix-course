# 00 · Setup & the toolchain

Goal: get the project running and understand what each tool does before we read
any application code. By the end you'll have the chat app live in your browser.

## Prerequisites

- **Java 17 or newer.** Jetty 12.1 requires Java 17+. Check with `java -version`.
- **Clojure CLI.** The `clj` / `clojure` command. Check with `clj --version`.
  Install via the [official guide](https://clojure.org/guides/install_clojure).
- **Node.js 18+ and npm.** ClojureScript reaches React through npm.

## The two build pipelines

A full-stack Clojure app has two compilers running side by side. This trips up
newcomers, so let's be explicit:

1. **Clojure (JVM).** Your `.clj` and `.cljc` files are compiled to JVM bytecode
   by the Clojure compiler, run inside a single long-lived JVM. You drive it from
   a **REPL**. This is the server.

2. **ClojureScript (browser).** Your `.cljs` and `.cljc` files are compiled to
   JavaScript by **shadow-cljs**, which also resolves npm packages (React) and
   bundles everything into `resources/public/js/main.js`. This is the client.

`.cljc` files are compiled by **both**. That's how `app.protocol` can be the one
true definition of the wire format shared across the boundary.

```
   .clj   ──► Clojure compiler ──► JVM bytecode ──► server (Jetty/Slipway)
   .cljc  ──► both
   .cljs  ──► shadow-cljs ──► JavaScript ──► browser (React/UIx)
```

## What each config file does

- **`deps.edn`** — Clojure dependencies and "aliases" (named dependency/path
  sets). `:dev` adds the REPL tooling and the `dev/` path; `:cljs` lists the
  JVM-side ClojureScript libraries that shadow-cljs needs.
- **`shadow-cljs.edn`** — the ClojureScript build. It reads its dependencies from
  the `:cljs` alias in `deps.edn` (`{:deps {:aliases [:cljs]}}`), so versions
  live in one place. The `:app` build targets `:browser` and calls
  `app.client/init` on load.
- **`package.json`** — npm packages: `react`, `react-dom`, `tailwindcss`, and the
  `shadow-cljs` npm wrapper.
- **`tailwind.config.js`** — tells Tailwind which files to scan for class names so
  it only emits the CSS you actually use.

## Run it

From `project/`:

```bash
npm install
```

Then start three processes. Three terminals is the simplest mental model:

```bash
# Terminal 1 — ClojureScript compile + hot reload
#   shadow-cljs is a Clojure dep (deps.edn :cljs alias); we launch it via the
#   Clojure CLI. It still uses node under the hood to pull in React from npm.
clojure -M:cljs -m shadow.cljs.devtools.cli watch app

# Terminal 2 — Tailwind CSS build + watch
npx tailwindcss -i resources/public/css/input.css -o resources/public/css/app.css --watch

# Terminal 3 — server REPL
clj -M:dev
```

In terminal 3, at the `user=>` prompt:

```clojure
(go)        ;; starts Jetty/Slipway on http://localhost:3000
```

Open **http://localhost:3000** in two browser tabs. Type a name and a message in
one tab; it appears in both, and the "N online" count reflects both tabs. Close a
tab and the count drops. You've just seen broadcast, presence, and reconnect.

### The REPL is the point

Notice you started the server *from a REPL*, not with a `run` command. In
Clojure, the REPL is the primary development surface. `dev/user.clj` gives you:

```clojure
(go)     ;; start the server
(reset)  ;; restart it after backend changes
(stop)   ;; stop it
```

You can also poke at live state without restarting:

```clojure
(count @app.ws/clients)   ;; how many sockets are connected right now
@app.ws/history           ;; the in-memory message history
```

Reloading changed namespaces and re-running a function beats restarting a process
every time. Keep the REPL open the whole session.

## Troubleshooting

- **Port 3000 in use** → `(stop)` then `(go)`, or change the port in
  `app.server/config`.
- **Blank page / "main.js 404"** → shadow-cljs hasn't finished the first compile.
  Wait for `Build completed` in terminal 1.
- **No styling** → the Tailwind watcher (terminal 2) hasn't produced
  `resources/public/css/app.css` yet, or `tailwind.config.js` content paths are
  wrong.
- **`(go)` throws on a class not found** → make sure you launched with `-M:dev`
  so the dependencies resolve.

Next: **01 · ClojureScript fundamentals.**
