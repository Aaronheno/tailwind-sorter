# Class Sorter & Formatter for Tailwind CSS

A plugin for JetBrains IDEs (IntelliJ IDEA, WebStorm, PhpStorm, PyCharm, Rider and the rest, 2025.2 and newer) that sorts Tailwind CSS classes into the official recommended order.

- Sorts `class="..."`, `className="..."` and `@apply` lists.
- Whole file, or only the class lists inside the selection.
- **Code | Sort Tailwind Classes**, the editor context menu, or `Alt+Shift+T`.
- Works offline. No Node.js, no Prettier, no project setup.
- One undo step restores the file.

## Install

In the IDE: **Settings | Plugins | Marketplace**, search for "Class Sorter & Formatter for Tailwind CSS" and press Install. The plugin's page is on the [JetBrains Marketplace](https://plugins.jetbrains.com/plugin/37269-class-sorter--formatter-for-tailwind-css).

## What it does not do

- It does not read your `tailwind.config` or `@theme`. Custom theme names such as `bg-primary` are sorted as if your theme defines them.
- It leaves class lists that contain template expressions (`{{ }}`, `{ }`, `<% %>`, `<?= ?>`, a `$variable`, Blade directives, Razor `@` code) untouched.
- It leaves an `@apply` list untouched when one of its classes is not a Tailwind utility it knows (for example a custom `@utility`), so text after `@apply` in comments, strings or prose is left alone unless it is made only of Tailwind classes.
- It does not sort inside `clsx()`, `cn()` or other function calls, and it does not run on save.

## Order

The order is generated from Tailwind CSS 4.3.5 (`tools/gen-order`). On a test set of 5,000 class lists made of standard Tailwind classes, the output is identical to `prettier-plugin-tailwindcss` 0.8.1. Classes the plugin does not recognise go first, as in the official order.

## Build

Needs JDK 21.

```
./gradlew buildPlugin test
```

The plugin archive is written to `build/distributions`.

To regenerate the order table after a Tailwind release:

```
cd tools/gen-order && npm install --ignore-scripts && node gen.mjs
```

## Licence

MIT. See `LICENSE` and `NOTICE`. This project is not affiliated with or endorsed by Tailwind Labs.
