# Full-Stack ClojureScript: WebSockets with Slipway & Jetty

A hands-on course that teaches **ClojureScript** as the primary skill, using
**React (via UIx)** and **Tailwind CSS** as supporting technologies, and centred
on a real, end-to-end problem: **modelling data transfer between a Clojure
backend and a ClojureScript frontend over a WebSocket.**

The backend uses **[Factor House's Slipway](https://github.com/factorhouse/slipway)**
as a thin Clojure companion to embedded **Jetty 12.1**, and uses **Jetty's own
native WebSocket support** — *not* Sente or any other WebSocket library.

You said you've written Clojure before and are coming back to it, but are new to
ClojureScript. The course is paced for exactly that: it moves quickly through
Clojure-the-language and spends its time on what's genuinely new — the CLJS
toolchain, React interop, and the client/server message protocol.

---

## What you'll build

A small but complete **real-time chat app** that exercises every interaction
pattern you'd use in a production app:

- **Fire-and-forget events** (client → server)
- **Request/response (RPC)** with correlation IDs and Promises
- **Server push / broadcast** (server → all clients)
- **Initial-state replay** on connect (message history)
- **Presence** (live "N online" count)
- **Auto-reconnect** with backoff
- **Schema-validated** messages on the server boundary

All of it over **one WebSocket endpoint** (`/chsk`), with messages modelled as
plain Clojure data and serialized with **Transit**.

---

## The stack at a glance

| Layer | Choice | Why |
|-------|--------|-----|
| Language (frontend) | ClojureScript | The focus of the course |
| UI / React | **UIx 1.4.9** | Modern, thin hooks-based React wrapper |
| Styling | **Tailwind CSS 3** | Utility-first, no separate CSS files |
| Build (frontend) | **shadow-cljs** | Best-in-class npm/React interop for CLJS |
| Language (backend) | Clojure 1.12 | Shared `.cljc` protocol with the frontend |
| HTTP server | **Slipway 2.0.6** → Jetty 12.1.10 | Models Jetty faithfully, brings native WS |
| WebSocket | **Jetty native API** | `WebSocketUpgradeHandler` + `Session$Listener` |
| Wire format | **Transit-JSON** | Round-trips real Clojure values CLJ↔CLJS |
| Validation | **Malli** | Schema for the message boundary (in `.cljc`) |

---

## How to read this course

The lessons in `course/` are numbered and build on each other:

00. **Setup & the toolchain** — install everything, run the project, see it work.
01. **ClojureScript fundamentals** — what differs from Clojure (the fast lane).
02. **UIx & React** — components, hooks, interop.
03. **Tailwind CSS** — utility styling inside ClojureScript.
04. **The backend: Slipway & Jetty 12** — how Slipway models Jetty; the handler chain.
05. **Native Jetty WebSockets** — the upgrade handshake, `Session$Listener`, sending frames; *no external library*.
06. **Modelling data transfer** — the heart of the course: envelopes, Transit, RPC vs push, schemas, versioning.
07. **The frontend WebSocket client** — reconnect, RPC Promises, push subscriptions.
08. **Capstone** — assembling the chat app; reading the code top to bottom.
09. **Production & security** — Origin/CSRF on the handshake, HTTPS/WSS, backpressure, scaling.

The runnable code lives in `project/`. Each lesson points at the exact files it
explains, so you can read a lesson and then read the real code beside it.

---

## Quick start

You need: **[mise-en-place](https://mise.jdx.dev/getting-started.html)** which will install: **Java 17+**, **Clojure CLI** (`clj`), and **Node.js 18+** (`npm`).

```bash
cd project

# 1. Frontend npm deps (React 19 + Tailwind CLI). shadow-cljs itself is a
#    Clojure dependency (deps.edn :cljs alias), launched via the Clojure CLI.
npm install

# 2. In three terminals (or use a process runner):

#   a) compile ClojureScript and hot-reload it (shadow uses node for npm/React)
clojure -M:cljs -m shadow.cljs.devtools.cli watch app

#   b) build Tailwind CSS and watch for changes
npx tailwindcss -i resources/public/css/input.css -o resources/public/css/app.css --watch

#   c) start the Clojure REPL and the server
clj -M:dev
#   then at the REPL prompt:
#   user=> (go)

# 3. Open http://localhost:3000  — open it in two tabs to see broadcast + presence.
```

Everything is served from **one origin** (`localhost:3000`): the Slipway server
serves `index.html`, the compiled JS, the Tailwind CSS, *and* the `/chsk`
WebSocket. That keeps the browser's same-origin WebSocket trivial during
development — no CORS, no proxy.

> **Tip:** for a production build, run
> `clojure -M:cljs -m shadow.cljs.devtools.cli release app` and
> `npm run release:css`, then `clj -M -m app.server`.

---

## Project layout

```
project/
├── deps.edn                     Clojure deps + :dev / :cljs aliases
├── shadow-cljs.edn              ClojureScript build config
├── package.json                 React 19 + Tailwind CLI (npm)
├── tailwind.config.js           Tailwind content paths
├── dev/user.clj                 REPL helpers: (go) (reset) (stop)
├── resources/
│   ├── logback.xml              logging
│   └── public/
│       ├── index.html           SPA shell
│       └── css/input.css        Tailwind entry
└── src/app/
    ├── protocol.cljc            ★ shared message protocol (CLJ + CLJS)
    ├── server.clj               Slipway boot + native WS handler chain
    ├── ws.clj                   ★ native Jetty WebSocket layer + dispatch
    ├── handler.clj              plain HTTP routes (serves the SPA)
    ├── ws_client.cljs           ★ browser WS client (reconnect, RPC, push)
    ├── ui.cljs                  UIx components
    └── client.cljs              frontend entry point
```

The three ★ files are where the course's core idea lives: a single protocol,
spoken identically on both ends, over Jetty's native WebSocket.

Start with **`course/00-setup.md`**.
