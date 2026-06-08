# 03 · Tailwind CSS

Tailwind is the lightest of the supporting technologies: you compose a UI from
small utility classes written directly in your component's `:class` strings.
There are no separate `.css` files to maintain and no naming bikeshedding.

> Files for this lesson: `tailwind.config.js`, `resources/public/css/input.css`,
> any `:class` in `src/app/ui.cljs`.

## How it works in this project

1. `resources/public/css/input.css` contains the three Tailwind directives:

   ```css
   @tailwind base;
   @tailwind components;
   @tailwind utilities;
   ```

2. The Tailwind CLI **scans** the files listed in `tailwind.config.js` `content`
   for class names you actually use, and emits only those into
   `resources/public/css/app.css`:

   ```js
   content: [
     "./resources/public/index.html",
     "./resources/public/js/**/*.js",   // the COMPILED cljs output
     "./src/**/*.cljs",
     "./src/**/*.cljc"
   ]
   ```

3. `index.html` links the generated file: `<link href="/css/app.css">`.

You run the watcher (`npm run dev:css`) and it rebuilds `app.css` whenever a class
appears or disappears in your source.

### Why scan both `src/**/*.cljs` and the compiled `js/**/*.js`?

Tailwind finds class names by plain-text matching. Scanning your `.cljs` source
catches classes written as ordinary string literals. Scanning the compiled JS is a
safety net for classes that survive compilation. Listing both is the robust
choice for ClojureScript.

> **Gotcha — no dynamically-constructed class names.** Tailwind can't see a class
> you build at runtime like `(str "bg-" color "-500")` *unless that literal exists
> somewhere in the scanned source*. In `app.ui` we keep full literals in the code
> — e.g. the connection badge maps status to the complete string `"bg-green-500"`
> / `"bg-amber-500"` / `"bg-red-500"` rather than assembling them — precisely so
> Tailwind's scanner emits them. Keep class names as whole literals.

## Reading the classes

Tailwind classes are terse but predictable once you know the vocabulary:

| Class | Meaning |
|-------|---------|
| `p-4` / `px-3` / `py-2` | padding (all / x-axis / y-axis), in 0.25rem steps |
| `mt-10` / `mx-auto` | margin top / horizontal auto-center |
| `flex` / `flex-col` / `gap-2` | flexbox, column direction, gap between children |
| `rounded-lg` / `rounded-2xl` | border radius |
| `bg-white` / `bg-indigo-600` | background colour (palette + shade 50–950) |
| `text-sm` / `font-semibold` | font size / weight |
| `text-slate-700` | text colour |
| `shadow` / `shadow-sm` | box shadow |
| `hover:bg-indigo-700` | a variant — apply on hover |
| `disabled:opacity-40` | a variant — apply when the element is disabled |
| `overflow-y-auto` | scroll vertically when content overflows |
| `max-w-xl` / `w-full` / `h-[36rem]` | sizing; `[..]` is an arbitrary value |

So this, from `app.ui`:

```clojure
($ :button {:class "rounded-md bg-indigo-600 px-4 py-1 text-sm font-medium text-white
                    hover:bg-indigo-700 disabled:opacity-40"} "Send")
```

reads as: rounded medium corners, indigo background, horizontal padding 1rem,
small white semibold text, darker on hover, faded when disabled. No CSS file
touched.

## Why this pairs well with ClojureScript

- **Co-location.** The style lives in the same expression as the markup, so a
  component is self-contained — good for the data-oriented, locally-reasoned style
  Clojure encourages.
- **No naming.** You never invent `.chat-message-author--highlighted`. There's no
  CSS namespace to keep in sync with your component tree.
- **Tree-shaken.** The output only contains classes you used, so the CSS file
  stays tiny.

For long or repeated class strings you can pull them into a `def`:

```clojure
(def card "rounded-lg bg-white px-3 py-2 shadow-sm")
($ :div {:class card} ...)
```

Or conditionally combine them with `str` / `cond` — just remember the gotcha
above: every class *fragment* must appear as a literal somewhere.

That's all the Tailwind you need. The rest of the course is back to Clojure and
the WebSocket protocol.

Next: **04 · The backend: Slipway & Jetty 12.**
