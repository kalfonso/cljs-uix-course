/** @type {import('tailwindcss').Config} */
module.exports = {
  // Scan the compiled ClojureScript output AND the source so class names used
  // inside UIx components are detected by Tailwind's JIT engine.
  content: [
    "./resources/public/index.html",
    "./resources/public/js/**/*.js",
    "./src/**/*.cljs",
    "./src/**/*.cljc"
  ],
  theme: {
    extend: {}
  },
  plugins: []
};
