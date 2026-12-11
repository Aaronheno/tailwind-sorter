// Generates the Java sorter's order table and parity fixtures from the real Tailwind CSS
// and prettier-plugin-tailwindcss installed in ./node_modules.
//
//   cd tools/gen-order && npm install --ignore-scripts && node gen.mjs
//
// Writes:
//   src/main/resources/tailwind-order.tsv      sort keys (see format notes below)
//   src/test/resources/parity.tsv              golden cases, seed 1
//   src/test/resources/parity-holdout.tsv      golden cases, seed 2 (never tune against it)
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';

const here = path.dirname(fileURLToPath(import.meta.url));
const repo = path.resolve(here, '../..');
const twDir = path.join(here, 'node_modules/tailwindcss');
const twVersion = JSON.parse(fs.readFileSync(path.join(twDir, 'package.json'), 'utf8')).version;
const pluginDir = path.join(here, 'node_modules/prettier-plugin-tailwindcss');
const pluginVersion = JSON.parse(fs.readFileSync(path.join(pluginDir, 'package.json'), 'utf8')).version;
const prettierVersion = JSON.parse(fs.readFileSync(path.join(here, 'node_modules/prettier/package.json'), 'utf8')).version;

const tw = await import(pathToFileURL(path.join(twDir, 'dist/lib.mjs')).href);
const ds = await tw.__unstable__loadDesignSystem('@import "tailwindcss";', {
  base: twDir,
  loadStylesheet: async (id) => {
    if (id !== 'tailwindcss') throw new Error(`unexpected stylesheet import ${id}`);
    const p = path.join(twDir, 'index.css');
    return { base: twDir, path: p, content: fs.readFileSync(p, 'utf8') };
  },
});

// ---------- sort keys ----------
// Same propertySort comparison Tailwind's compileCandidates uses (minus variants and the name tie-break).
function cmpSort(a, b) {
  let h = 0;
  while (h < a.order.length && h < b.order.length && a.order[h] === b.order[h]) h++;
  return (a.order[h] ?? Infinity) - (b.order[h] ?? Infinity) || b.count - a.count;
}
// A candidate's rank is set by its first generated rule, i.e. its smallest propertySort.
function keyOf(cls) {
  let best = null;
  for (const cand of ds.parseCandidate(cls)) {
    for (const { propertySort } of ds.compileAstNodes(cand)) {
      if (!best || cmpSort(propertySort, best) < 0) best = propertySort;
    }
  }
  return best;
}
const keyIds = new Map();
const keyLines = [];
function kid(cls) {
  const k = keyOf(cls);
  if (!k) return '-';
  const s = `${k.order.join('.')};${k.count}`;
  if (!keyIds.has(s)) {
    keyIds.set(s, keyIds.size);
    keyLines.push(`K\t${keyIds.size - 1}\t${k.order.join('.')}\t${k.count}`);
  }
  return String(keyIds.get(s));
}

// Property order list (not exported by Tailwind): lift it from the bundle, then prove it.
const bundle = fs.readFileSync(path.join(twDir, 'dist/lib.mjs'), 'utf8');
const m = bundle.match(/\["container-type","pointer-events",[^\]]*\]/);
if (!m) throw new Error('property order list not found in tailwindcss bundle');
const propOrder = JSON.parse(m[0]);
propOrder.forEach((p, i) => {
  const k = keyOf(`[${p}:1]`);
  if (!k || k.order.length !== 1 || k.order[0] !== i) throw new Error(`property order check failed for ${p}`);
});

// Exact table: every class Tailwind suggests, plus every static utility.
const classList = ds.getClassList();
const exact = new Map();
for (const [name, meta] of classList) exact.set(name, meta.modifiers ?? []);
for (const name of ds.utilities.keys('static')) if (!exact.has(name)) exact.set(name, []);
const exactLines = [];
for (const [name, modifiers] of exact) {
  const k = kid(name);
  if (k === '-') continue;
  // A bare number modifier can also make a fraction (w-3/7), so it is probed apart from an arbitrary one.
  let num = kid(`${name}/50`);
  if (num === '-' && modifiers.length && /^\d+$/.test(modifiers[0])) num = kid(`${name}/${modifiers[0]}`);
  const arb = kid(`${name}/[50%]`);
  // A named modifier resolves against the theme; 'tight' (--leading-tight) shows whether this utility reads one.
  const named = kid(`${name}/tight`);
  const enc = (x) => (x === k ? '=' : x);
  exactLines.push(`U\t${name}\t${k}\t${enc(num)}\t${enc(arb)}\t${enc(named)}`);
}

// Probes per functional root: arbitrary samples (untyped, untyped + modifier, typed) and bare values.
// The Java side classifies a value with a port of Tailwind's inferDataType and uses the sample
// whose type signature matches, so any value of that shape gets the key Tailwind would give it.
const ARB = [
  '#123456', '#abc', 'red', 'transparent', 'currentcolor', 'rgb(1,2,3)', 'rgba(0,0,0,0.5)', 'hsl(0_0%_0%)',
  'oklch(50%_0.1_200)', 'color-mix(in_oklab,red,blue)', 'light-dark(red,blue)',
  '13px', '1.5rem', '100vh', '-4px', '50%', '-50%', '1.5', '-1.5', '3', '0', '-1', '.5', '-45deg', '16/9', '1_/_2',
  'url(/img.png)', 'linear-gradient(red,blue)', 'radial-gradient(red,blue)', 'image-set(url(a.png)_1x)',
  'url(a.png),url(b.png)', 'var(--x)', 'calc(100%-2rem)', 'min(10px,5vw)', 'clamp(1rem,2vw,3rem)',
  'repeat(2,minmax(0,1fr))', 'theme(--color-red-500)', '--spacing(4)', '45deg', '0.5turn',
  '1fr_2fr', '0_0_10px_rgba(0,0,0,0.5)', '10px_20px', '1px_2px_3px', '1_2_3', '1_2', 'center', 'left_top',
  'auto', 'cover', 'contain', 'auto_100%', 'thin', 'medium', 'thick', 'larger', 'small', 'serif',
  'sans-serif', 'Inter', "'Open_Sans'", 'Inter,sans-serif', 'none', 'inherit', 'x', 'foo_bar', 'attr(data-x)',
  '2fr', 'span_2', '1/3', 'ease-in', 'cubic-bezier(0.4,0,0.2,1)', '0.5s', '200ms', 'rotate(45deg)', 'blur(4px)',
  'rect(0,0,0,0)', "'x'", '"x"', 'counter(item)', 'top', 'bottom_right', '10%_20%', '1px_solid_red',
];
const TYPES = {
  color: '#123456', length: '13px', percentage: '50%', ratio: '16/9', number: '1.5', integer: '3',
  url: 'url(/a.png)', position: 'center', 'bg-size': 'cover', 'line-width': 'thin',
  image: 'linear-gradient(red,blue)', 'family-name': 'Inter', 'generic-name': 'serif',
  'absolute-size': 'small', 'relative-size': 'larger', angle: '45deg', vector: '1_2_3',
};
// TailwindOrder.java looks bare samples up by value: integer, quarter step, other decimal, fraction, percent
// (75% because some roots only take 50%..200%), then exact values that some roots treat specially.
const BARE = ['13', '2.5', '2.3', '3/7', '75%', '0', '1', '100'];
const roots = ds.utilities.keys('functional');
const rootLines = [];
for (const root of roots) {
  const plain = ARB.map((v) => kid(`${root}-[${v}]`));
  const withMod = ARB.map((v) => kid(`${root}-[${v}]/50`));
  const typed = Object.entries(TYPES).map(([t, v]) => kid(`${root}-[${t}:${v}]`));
  const bare = BARE.map((v) => kid(`${root}-${v}`));
  rootLines.push(`R\t${root}\t${plain.join(',')}\t${withMod.join(',')}\t${typed.join(',')}\t${bare.join(',')}`);
}

// Variants: registration order, kind and compounding flags drive Tailwind's variant comparator.
const variantLines = [];
for (const [name, v] of ds.variants.entries()) {
  const group = ds.variants.compareFns.has(v.order) ? 'g' : '';
  variantLines.push(`V\t${name}\t${v.kind}\t${v.order}\t${v.compounds}\t${v.compoundsWith}\t${group}`);
}
const themeLines = [];
for (const [ns, tag] of [['--breakpoint', 'TB'], ['--container', 'TC']]) {
  for (const [k, val] of ds.theme.namespace(ns)) if (k !== null) themeLines.push(`${tag}\t${k}\t${val}`);
}

const orderOut = [
  `# tailwindcss ${twVersion} default theme; generated by tools/gen-order/gen.mjs, do not edit`,
  '# P: CSS property order. K: id, property-order indexes, declaration count. U: class, key, key with /50, with /[50%], with /tight (= same, - invalid).',
  '# A/Y/B: probe sample headers. R: functional root; keys for A samples, A samples with /50, Y typed samples, B bare values (- invalid).',
  '# V: variant name, kind, order, compounds, compoundsWith, g if ordered by a group comparator. TB/TC: breakpoint/container theme.',
  `P\t${propOrder.join(',')}`,
  `A\t${ARB.join('\t')}`,
  `Y\t${Object.keys(TYPES).join('\t')}`,
  `B\t${BARE.join('\t')}`,
  ...variantLines,
  ...themeLines,
  ...keyLines,
  ...exactLines,
  ...rootLines,
].join('\n') + '\n';
const orderFile = path.join(repo, 'src/main/resources/tailwind-order.tsv');
fs.writeFileSync(orderFile, orderOut);
console.log(`wrote ${orderFile} (${orderOut.length} bytes, ${exactLines.length} classes, ${roots.length} roots)`);

// ---------- fixtures ----------
function rng(seed) {
  // mulberry32
  return () => {
    seed |= 0;
    seed = (seed + 0x6d2b79f5) | 0;
    let t = Math.imul(seed ^ (seed >>> 15), 1 | seed);
    t = (t + Math.imul(t ^ (t >>> 7), 61 | t)) ^ t;
    return ((t ^ (t >>> 14)) >>> 0) / 4294967296;
  };
}
const names = classList.map(([n]) => n);
const negatives = names.filter((n) => n.startsWith('-'));
const colorClasses = names.filter((n) => /-(?:[a-z]+-\d{2,3}|black|white|transparent|current|inherit)$/.test(n) && exact.get(n)?.length);
const staticVariants = [...ds.variants.entries()].filter(([, v]) => v.kind === 'static').map(([n]) => n);
const compoundable = [...ds.variants.entries()].filter(([, v]) => v.kind === 'static' && v.compounds & 2).map(([n]) => n);
const rootSet = new Set([...roots, ...ds.utilities.keys('static')]);
const byRoot = new Map();
for (const n of names) for (const root of rootSet) if (n.startsWith(root + '-')) (byRoot.get(root) ?? byRoot.set(root, []).get(root)).push(n);

const CUSTOM = ['btn', 'btn-primary', 'js-toggle', 'card__title', 'card--active', 'is-open', 'navbar', 'hero', 'wrapper', 'icon',
  'media-object', 'u-hidden', 'c-header', 'o-layout', 'qa-submit', 'tooltip', 'dropdown-menu', 'modal-backdrop', 'avatar',
  'page__footer', 'menu-item', 'chip', 'badge-new', 'sidebar', 'form-control', 'has-error', 'nav-link', 'clearfix'];

function makeCase(r) {
  const pick = (a) => a[Math.floor(r() * a.length)];
  const int = (lo, hi) => lo + Math.floor(r() * (hi - lo + 1));
  const units = ['px', 'rem', 'em', '%', 'vh', 'vw', 'ch'];
  const arbValue = () => pick([
    () => `${int(0, 999)}px`, () => `${int(1, 40) / 4}rem`, () => `${int(1, 100)}%`, () => `${int(1, 100)}${pick(units)}`,
    () => `#${int(0, 0xffffff).toString(16).padStart(6, '0')}`, () => `#${int(0, 0xfff).toString(16).padStart(3, '0')}`,
    () => `rgb(${int(0, 255)},${int(0, 255)},${int(0, 255)})`, () => `rgba(0,0,0,0.${int(1, 9)})`,
    () => pick(['red', 'blue', 'tomato', 'rebeccapurple', 'transparent']), () => `${int(1, 9)}`, () => `${int(1, 9)}.${int(1, 9)}`,
    () => `calc(100%-${int(1, 9)}rem)`, () => `var(--${pick(['gap', 'size', 'brand', 'x'])})`, () => `${int(1, 4)}fr_${int(1, 4)}fr`,
    () => `url(/img/${pick(['a', 'hero', 'bg'])}.png)`, () => `linear-gradient(${pick(['red', '#fff'])},${pick(['blue', 'transparent'])})`,
    () => `${int(0, 360)}deg`, () => `${int(1, 16)}/${int(1, 9)}`, () => `0_0_${int(1, 20)}px_rgba(0,0,0,0.${int(1, 9)})`,
    () => `${int(1, 9)}px_${int(1, 9)}px`, () => pick(['auto', 'center', 'cover', 'thin', 'medium', 'larger', 'serif', 'Inter', "'Open_Sans'"]),
    () => `min(${int(1, 99)}px,${int(1, 9)}vw)`, () => `repeat(${int(2, 6)},minmax(0,1fr))`,
  ])();
  const arbRoots = ['w', 'h', 'min-w', 'max-w', 'size', 'p', 'px', 'py', 'pt', 'm', 'mx', 'mt', '-mt', '-mx', 'gap', 'top', 'left', 'inset',
    'bg', 'text', 'border', 'border-t', 'outline', 'ring', 'shadow', 'stroke', 'fill', 'decoration', 'font', 'leading', 'tracking',
    'rounded', 'grid-cols', 'grid-rows', 'col', 'z', 'opacity', 'rotate', 'translate-x', 'scale', 'duration', 'ease', 'delay',
    'aspect', 'columns', 'basis', 'flex', 'order', 'content', 'from', 'via', 'to', 'accent', 'caret', 'placeholder', 'blur',
    'drop-shadow', 'bg-linear', 'object', 'indent', 'underline-offset', 'divide', 'divide-x', 'space-x', 'scroll-m', 'line-clamp'];
  const arbitrary = () => `${pick(arbRoots)}-[${arbValue()}]`;
  const plain = () => (r() < 0.5 ? pick(names) : pick(byRoot.get(pick(arbRoots)) ?? names));
  const bare = () => `${pick(['w', 'h', 'p', 'm', 'mt', 'gap', 'z', 'opacity', 'grid-cols', 'col-span', 'order', 'rotate', 'duration', 'inset-x', 'top', 'scale', 'line-clamp', 'size', 'basis'])}-${pick([`${int(13, 99)}`, `${int(1, 30)}.5`, `${int(1, 9)}.${int(1, 9)}`, `${int(1, 6)}/${int(2, 7)}`, `${int(1, 99)}%`])}`;
  const custom = () => pick(CUSTOM);
  const common = ['hover', 'focus', 'focus-visible', 'active', 'disabled', 'md', 'lg', 'sm', 'xl', '2xl', 'dark', 'first', 'last', 'group-hover', 'peer-focus'];
  const variant = () => r() < 0.4 ? pick(common) : pick([
    () => pick(staticVariants), () => pick(['hover', 'focus', 'md', 'lg', 'sm', 'xl', '2xl', 'dark', 'active', 'disabled', 'first', 'last']),
    () => `${pick(['group', 'peer'])}-${pick(compoundable)}`, () => `${pick(['group', 'peer'])}-${pick(['hover', 'focus', 'checked'])}/${pick(['item', 'card', 'nav'])}`,
    () => `${pick(['not', 'has', 'in'])}-${pick(compoundable)}`, () => `has-[${pick(['>img', '>p', ':checked', '.active'])}]`,
    () => `group-[.${pick(['is-open', 'active', 'dark'])}]`, () => `peer-[${pick(['.x', ':focus'])}]`,
    () => `data-${pick(['active', 'open', 'loading'])}`, () => `data-[${pick(['state', 'size', 'side'])}=${pick(['open', 'closed', 'lg', 'left'])}]`,
    () => `aria-${pick(['busy', 'checked', 'disabled', 'expanded', 'hidden', 'pressed', 'readonly', 'required', 'selected'])}`,
    () => `aria-[${pick(['sort', 'current', 'invalid'])}=${pick(['ascending', 'page', 'true'])}]`,
    () => `${pick(['group', 'peer'])}-${pick(['aria-checked', 'data-[state=open]', 'data-active', 'aria-expanded'])}`,
    () => `supports-[${pick(['display:grid', 'backdrop-filter', 'gap:1rem', 'not(display:grid)'])}]`, () => `supports-${pick(['grid', 'flex'])}`,
    () => `${pick(['min', 'max'])}-[${int(200, 1600)}px]`, () => `${pick(['min', 'max'])}-[${int(20, 100)}rem]`,
    () => `max-${pick(['sm', 'md', 'lg', 'xl', '2xl'])}`, () => `min-${pick(['sm', 'md', 'lg', 'xl', '2xl'])}`,
    () => `@${pick(['3xs', 'xs', 'sm', 'md', 'lg', 'xl', '2xl', '4xl', '7xl'])}`, () => `@max-${pick(['xs', 'sm', 'md', 'lg', 'xl'])}`,
    () => `@min-${pick(['xs', 'md', 'lg'])}`, () => `@[${int(200, 900)}px]`, () => `@max-[${int(20, 60)}rem]`, () => `@${pick(['md', 'lg'])}/${pick(['main', 'sidebar'])}`,
    () => `nth-${int(1, 9)}`, () => `nth-[${pick(['2n+1', '3n', 'odd'])}]`, () => `nth-last-${int(1, 4)}`, () => `nth-of-type-${int(1, 4)}`,
    () => pick(['[&>*]', '[&_p]', '[.dark_&]', '[&:nth-child(3)]', '[@media(min-width:900px)]', '[@supports(display:grid)]', '[&.active]', '[&[data-x]]', '[&_svg]', '[&:hover]']),
    () => pick(['*', '**', 'before', 'after', 'placeholder', 'file', 'marker', 'selection', 'first-letter', 'backdrop']),
  ])();
  const utility = () => {
    const x = r();
    if (x < 0.5) return plain();
    if (x < 0.57) return pick([
      () => `w-[${int(1, 999)}px]`, () => `bg-[#${int(0, 0xffffff).toString(16).padStart(6, '0')}]`, () => `text-[${int(8, 72)}px]`,
      () => `text-[#${int(0, 0xfff).toString(16).padStart(3, '0')}]`, () => `grid-cols-[${int(1, 4)}fr_${int(1, 4)}fr]`, () => `h-[${int(1, 100)}vh]`,
    ])();
    if (x < 0.75) return arbitrary();
    if (x < 0.85) return `${pick(colorClasses)}/${pick(['50', '25', '75', '10', '90', `${int(1, 99)}`, `[0.${int(1, 9)}]`, `[${int(1, 99)}%]`])}`;
    if (x < 0.93) return pick(negatives);
    if (x < 0.97) return bare();
    return `[${pick(['mask-type:luminance', 'content-visibility:auto', '--my-var:10px', 'grid-area:1/1', 'font-variant-ligatures:none', 'color:red', 'display:grid'])}]`;
  };
  const one = () => {
    const x = r();
    if (x < 0.12) return custom();
    let u = utility();
    if (r() < 0.06) u = r() < 0.5 ? `!${u}` : `${u}!`;
    if (r() < 0.35) {
      const n = r() < 0.7 ? 1 : r() < 0.7 ? 2 : 3;
      const vs = Array.from({ length: n }, variant);
      if (r() < 0.03 && !u.includes('!')) return `!${vs.join(':')}:${u}`; // v4 rejects this; checks both sides agree
      return `${vs.join(':')}:${u}`;
    }
    return u;
  };
  const n = int(2, 12);
  const classes = [];
  while (classes.length < n) {
    if (classes.length && r() < 0.08) classes.push(pick(classes));
    else classes.push(one());
  }
  const sep = () => (r() < 0.85 ? ' ' : pick(['  ', '\n', ' \n  ', '\t', '   ']));
  let s = classes[0];
  for (let i = 1; i < classes.length; i++) s += sep() + classes[i];
  if (r() < 0.1) s = pick([' ', '  ', '\n', '\n  ']) + s;
  if (r() < 0.1) s += pick([' ', '  ', '\n', '\n  ']);
  return s;
}

// Custom names must have no Tailwind root at all, so the Java guess for unknown theme values never applies.
for (const c of CUSTOM) {
  const parts = c.split('-');
  for (let i = 1; i <= parts.length; i++) if (rootSet.has(parts.slice(0, i).join('-'))) throw new Error(`custom class ${c} has a Tailwind root`);
  if (keyOf(c)) throw new Error(`custom class ${c} is a Tailwind class`);
}

const prettier = await import(pathToFileURL(path.join(here, 'node_modules/prettier/index.mjs')).href);
const stylesheet = path.join(here, 'tailwind.css');
async function expected(inputs) {
  const out = [];
  for (let i = 0; i < inputs.length; i += 250) {
    const chunk = inputs.slice(i, i + 250);
    const html = chunk.map((c) => `<div class="${c}"></div>`).join('\n');
    const formatted = await prettier.format(html, {
      parser: 'html',
      filepath: path.join(here, 'fixture.html'),
      plugins: [path.join(pluginDir, 'dist/index.mjs')],
      tailwindStylesheet: stylesheet,
      printWidth: 100000,
    });
    const got = [...formatted.matchAll(/class="([^"]*)"/g)].map((x) => x[1]);
    if (got.length !== chunk.length) throw new Error(`prettier returned ${got.length} class attributes for ${chunk.length}`);
    out.push(...got);
  }
  return out;
}
const esc = (s) => s.replace(/\\/g, '\\\\').replace(/\t/g, '\\t').replace(/\n/g, '\\n').replace(/\r/g, '\\r');
async function writeFixtures(file, seed, count) {
  const r = rng(seed);
  const inputs = [];
  const seen = new Set();
  while (inputs.length < count) {
    const c = makeCase(r);
    if (c.includes('"') || seen.has(c)) continue;
    seen.add(c);
    inputs.push(c);
  }
  const outs = await expected(inputs);
  const lines = [
    `# tailwindcss ${twVersion}, prettier ${prettierVersion}, prettier-plugin-tailwindcss ${pluginVersion}; seed ${seed}; generated by tools/gen-order/gen.mjs`,
    '# input<TAB>expected; input escapes: \\\\ \\t \\n \\r',
    ...inputs.map((c, i) => `${esc(c)}\t${outs[i]}`),
  ];
  fs.writeFileSync(file, lines.join('\n') + '\n');
  console.log(`wrote ${file} (${count} cases)`);
}
fs.mkdirSync(path.join(repo, 'src/test/resources'), { recursive: true });
await writeFixtures(path.join(repo, 'src/test/resources/parity.tsv'), 1, 3500);
await writeFixtures(path.join(repo, 'src/test/resources/parity-holdout.tsv'), 2, 1500);
