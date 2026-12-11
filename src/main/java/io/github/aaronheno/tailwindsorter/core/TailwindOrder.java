package io.github.aaronheno.tailwindsorter.core;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Sorts Tailwind CSS class lists the way prettier-plugin-tailwindcss does, from a table generated
 * out of the real Tailwind CSS (tools/gen-order). Ports the parts of Tailwind that decide order:
 * candidate parsing, variant comparison, arbitrary-value type inference and the final sort.
 */
public final class TailwindOrder {
  private record Key(int[] order, int count) {}

  private record Exact(Key key, Key numberModifier, Key arbitraryModifier, Key namedModifier) {}

  private record Root(int[] plain, int[] withModifier, int[] typed, int[] bare) {}

  private record VariantDef(String kind, int order, int compounds, int compoundsWith, boolean grouped) {}

  /** A parsed variant; kind is "arbitrary", "static", "functional" or "compound". */
  private record Variant(String raw, String kind, String root, String selector, boolean relative,
      String value, boolean valueArbitrary, String modifier, Variant inner) {}

  private record Candidate(String raw, List<Variant> variants, Key key) {}

  private static final class Holder {
    static final TailwindOrder INSTANCE = load();

    private static TailwindOrder load() {
      try (InputStream in = TailwindOrder.class.getResourceAsStream("/tailwind-order.tsv")) {
        if (in == null) throw new IllegalStateException("tailwind-order.tsv missing from the plugin jar");
        return new TailwindOrder(in);
      } catch (IOException e) {
        throw new UncheckedIOException(e);
      }
    }
  }

  public static TailwindOrder bundled() {
    return Holder.INSTANCE;
  }

  private static final Pattern NAMED = Pattern.compile("[a-zA-Z0-9_.%-]+");
  private static final String ELLIPSIS = String.valueOf((char) 0x2026);
  private static final Pattern WHITESPACE = Pattern.compile("[\\t\\r\\f\\n ]+");

  private final Map<String, Integer> propIndex = new HashMap<>();
  private final List<Key> keys = new ArrayList<>();
  private final Map<String, Exact> exact = new HashMap<>();
  private final Map<String, Root> roots = new HashMap<>();
  private final Map<String, VariantDef> variants = new HashMap<>();
  private final Map<String, String> breakpoints = new HashMap<>();
  private final Map<String, String> containers = new HashMap<>();
  private String[] arbSamples = {};
  private List<String> typeNames = List.of();
  private List<String> bareSamples = List.of();
  /** Type signature of an arbitrary value -> index of the first probe sample with that signature. */
  private final Map<Integer, Integer> sampleBySignature = new HashMap<>();
  private int colorSample = -1;
  private int varSample = -1;

  TailwindOrder(InputStream in) throws IOException {
    BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
    for (String line; (line = r.readLine()) != null; ) {
      if (line.isEmpty() || line.startsWith("#")) continue;
      String[] f = line.split("\t", -1);
      switch (f[0]) {
        case "P" -> {
          String[] props = f[1].split(",");
          for (int i = 0; i < props.length; i++) propIndex.putIfAbsent(props[i], i);
        }
        case "A" -> arbSamples = Arrays.copyOfRange(f, 1, f.length);
        case "Y" -> typeNames = List.of(f).subList(1, f.length);
        case "B" -> bareSamples = List.of(f).subList(1, f.length);
        case "V" -> variants.put(f[1], new VariantDef(f[2], Integer.parseInt(f[3]), Integer.parseInt(f[4]),
            Integer.parseInt(f[5]), f[6].equals("g")));
        case "TB" -> breakpoints.put(f[1], f[2]);
        case "TC" -> containers.put(f[1], f[2]);
        case "K" -> {
          String[] o = f[2].isEmpty() ? new String[0] : f[2].split("\\.");
          int[] order = new int[o.length];
          for (int i = 0; i < o.length; i++) order[i] = Integer.parseInt(o[i]);
          keys.add(new Key(order, Integer.parseInt(f[3])));
        }
        case "U" -> {
          Key k = keys.get(Integer.parseInt(f[2]));
          exact.put(f[1], new Exact(k, modKey(f[3], k), modKey(f[4], k), modKey(f[5], k)));
        }
        case "R" -> roots.put(f[1], new Root(ids(f[2]), ids(f[3]), ids(f[4]), ids(f[5])));
        default -> { }
      }
    }
    for (int i = 0; i < arbSamples.length; i++) {
      String v = decode(arbSamples[i]);
      sampleBySignature.putIfAbsent(signature(v), i);
      if (colorSample < 0 && v.startsWith("#")) colorSample = i;
      if (varSample < 0 && v.startsWith("var(")) varSample = i;
    }
  }

  private Key modKey(String field, Key same) {
    return field.equals("=") ? same : field.equals("-") ? null : keys.get(Integer.parseInt(field));
  }

  private static int[] ids(String csv) {
    String[] p = csv.split(",");
    int[] out = new int[p.length];
    for (int i = 0; i < p.length; i++) out[i] = p[i].equals("-") ? -1 : Integer.parseInt(p[i]);
    return out;
  }

  private Key key(int id) {
    return id < 0 ? null : keys.get(id);
  }

  // ---------------------------------------------------------------- sorting

  /** Sorts a whitespace-separated class list; same result as prettier-plugin-tailwindcss on a class attribute. */
  public String sortClassList(String classList) {
    if (classList == null || classList.isEmpty() || classList.contains("{{")) return classList;
    if (WHITESPACE.matcher(classList).matches()) return " ";
    List<String> classes = new ArrayList<>();
    for (String c : WHITESPACE.split(classList)) if (!c.isEmpty()) classes.add(c);
    List<Candidate> items = new ArrayList<>(classes.size());
    Map<String, Candidate> parsed = new HashMap<>();
    for (String c : classes) items.add(parsed.computeIfAbsent(c, this::candidate));
    List<Integer> idx = new ArrayList<>();
    for (int i = 0; i < classes.size(); i++) idx.add(i);
    try {
      idx.sort((x, y) -> compareItems(classes.get(x), items.get(x), classes.get(y), items.get(y)));
    } catch (IllegalArgumentException inconsistentComparator) {
      return classList; // never rewrite user code on an internal inconsistency
    }
    StringBuilder out = new StringBuilder();
    Set<String> seen = new HashSet<>();
    for (int i : idx) {
      String c = classes.get(i);
      if (items.get(i) != null && !seen.add(c)) continue; // the plugin drops repeats of known classes only
      if (!out.isEmpty()) out.append(' ');
      out.append(c);
    }
    return out.toString();
  }

  /** True when every class in the whitespace-separated list is one Tailwind would generate CSS for. */
  public boolean recognisesAll(String classList) {
    for (String c : WHITESPACE.split(classList.trim())) if (candidate(c) == null) return false;
    return true;
  }

  private int compareItems(String a, Candidate ca, String b, Candidate cb) {
    boolean ea = a.equals("...") || a.equals(ELLIPSIS), eb = b.equals("...") || b.equals(ELLIPSIS);
    if (ea || eb) return ea == eb ? 0 : ea ? 1 : -1;
    if (ca == null || cb == null) return ca == cb ? 0 : ca == null ? -1 : 1;
    if (a.equals(b)) return 0;
    int c = compareVariantSets(ca.variants(), cb.variants());
    if (c != 0) return c;
    c = compareKeys(ca.key(), cb.key());
    return c != 0 ? c : naturalCompare(a, b);
  }

  /** Tailwind's propertySort comparison: first differing property index (missing sorts last), then more declarations first. */
  private static int compareKeys(Key a, Key b) {
    int[] x = a.order(), y = b.order();
    int h = 0;
    while (h < x.length && h < y.length && x[h] == y[h]) h++;
    boolean endX = h >= x.length, endY = h >= y.length;
    if (endX != endY) return endX ? 1 : -1;
    if (!endX) return Integer.compare(x[h], y[h]);
    return Integer.compare(b.count(), a.count());
  }

  /** Tailwind compares variant bitmasks; with each list sorted high-to-low that is a lexicographic compare. */
  private int compareVariantSets(List<Variant> a, List<Variant> b) {
    for (int i = 0; i < a.size() && i < b.size(); i++) {
      int c = compareVariants(a.get(i), b.get(i));
      if (c != 0) return c;
    }
    return Integer.compare(a.size(), b.size());
  }

  /** Port of Tailwind's natural string compare used as the final tie-break. */
  static int naturalCompare(String e, String i) {
    int r = e.length(), t = i.length(), n = Math.min(r, t);
    for (int s = 0; s < n; s++) {
      char l = e.charAt(s), p = i.charAt(s);
      if (isDigit(l) && isDigit(p)) {
        int c = s + 1, m = s + 1;
        while (c < r && isDigit(e.charAt(c))) c++;
        while (m < t && isDigit(i.charAt(m))) m++;
        String f = e.substring(s, c), h = i.substring(s, m);
        int w = new java.math.BigInteger(f).compareTo(new java.math.BigInteger(h));
        if (w != 0) return w;
        int sc = f.compareTo(h);
        if (sc != 0) return sc < 0 ? -1 : 1;
        continue;
      }
      if (l != p) return l - p;
    }
    return r - t;
  }

  private static boolean isDigit(char c) {
    return c >= '0' && c <= '9';
  }

  // ---------------------------------------------------------------- candidates

  /** Parses one class; null when Tailwind would not generate CSS for it (non-Tailwind class). */
  private Candidate candidate(String raw) {
    try {
      List<String> segs = segment(raw, ':');
      String t = segs.get(segs.size() - 1);
      List<Variant> vs = new ArrayList<>();
      for (int i = segs.size() - 2; i >= 0; i--) {
        Variant v = parseVariant(segs.get(i));
        if (v == null || !applies(v, 0)) return null;
        vs.add(v);
      }
      if (t.endsWith("!")) t = t.substring(0, t.length() - 1);
      else if (t.startsWith("!")) t = t.substring(1);
      if (t.isEmpty()) return null;
      Key k = utilityKey(t);
      if (k == null) return null;
      // Distinct variants, highest first, so two candidates compare like Tailwind's variant bitmasks.
      vs.sort((x, y) -> compareVariants(y, x));
      List<Variant> distinct = new ArrayList<>();
      for (Variant v : vs) {
        if (distinct.isEmpty() || compareVariants(distinct.get(distinct.size() - 1), v) != 0) distinct.add(v);
      }
      return new Candidate(raw, distinct, k);
    } catch (RuntimeException e) {
      return null;
    }
  }

  private Key utilityKey(String t) {
    Exact e = exact.get(t);
    if (e != null) return e.key();
    List<String> parts = segment(t, '/');
    if (parts.size() > 2) return null;
    String p = parts.get(0);
    String mod = parts.size() == 2 ? parts.get(1) : null;
    String[] modifier = mod == null ? null : parseModifier(mod);
    if (mod != null && modifier == null) return null;
    if (mod != null && (e = exact.get(p)) != null) {
      if (modifier[0].equals("arbitrary")) return e.arbitraryModifier();
      return mod.matches("\\d+(\\.\\d+)?") ? e.numberModifier() : e.namedModifier();
    }

    if (p.startsWith("[")) {
      if (!p.endsWith("]") || p.length() < 3) return null;
      char c1 = p.charAt(1);
      if (c1 != '-' && !(c1 >= 'a' && c1 <= 'z')) return null;
      String inner = p.substring(1, p.length() - 1);
      int f = inner.indexOf(':');
      if (f <= 0 || f == inner.length() - 1) return null;
      if (decode(inner.substring(f + 1)) == null) return null;
      Integer idx = propIndex.get(inner.substring(0, f));
      return new Key(idx == null ? new int[0] : new int[] {idx}, 1);
    }
    if (p.endsWith("]")) {
      int m = p.indexOf("-[");
      if (m == -1) return null;
      Root root = roots.get(p.substring(0, m));
      if (root == null) return null;
      String v = decode(p.substring(m + 2, p.length() - 1));
      if (v == null) return null;
      String type = null;
      for (int i = 0; i < v.length(); i++) {
        char c = v.charAt(i);
        if (c == ':') {
          type = v.substring(0, i);
          v = v.substring(i + 1);
          break;
        }
        if (c != '-' && !(c >= 'a' && c <= 'z')) break;
      }
      if (v.isBlank() || "".equals(type)) return null;
      return arbitraryKey(root, type, v, modifier != null);
    }
    if (p.endsWith(")")) {
      int m = p.indexOf("-(");
      if (m == -1) return null;
      Root root = roots.get(p.substring(0, m));
      if (root == null) return null;
      String h = p.substring(m + 2, p.length() - 1);
      List<String> w = segment(h, ':');
      String type = null;
      if (w.size() == 2) {
        type = w.get(0);
        h = w.get(1);
      }
      if (!h.startsWith("--") || !balanced(h)) return null;
      return arbitraryKey(root, type, "var(" + h + ")", modifier != null);
    }
    boolean first = true;
    for (String[] rv : rootsOf(p, roots::containsKey)) {
      if (rv[1] == null || !NAMED.matcher(rv[1]).matches()) continue;
      Key k = namedKey(roots.get(rv[0]), rv[1], mod, modifier, first);
      if (k != null) return k;
      first = false;
    }
    return null;
  }

  private Key arbitraryKey(Root root, String type, String value, boolean hasModifier) {
    if (type != null) {
      int t = typeNames.indexOf(type);
      if (t >= 0) return key(root.typed()[t]);
      value = "var(--x)"; // unknown type hint: Tailwind falls through to the untyped branch
    }
    int sig = signature(value);
    int[] probes = hasModifier ? root.withModifier() : root.plain();
    Integer s = sampleBySignature.get(sig);
    if (s != null) return key(probes[s]);
    // Unseen mix of types. Tailwind takes the first type the utility lists; the largest probed subset
    // of the value's types that this utility accepts stands in for it, else the untyped branch.
    int best = -1, bestBits = 0;
    for (Map.Entry<Integer, Integer> en : sampleBySignature.entrySet()) {
      int sub = en.getKey(), i = en.getValue(), bits = Integer.bitCount(sub);
      if (sub == 0 || (sub & ~sig) != 0 || probes[i] < 0) continue;
      if (bits > bestBits || (bits == bestBits && i < best)) {
        best = i;
        bestBits = bits;
      }
    }
    if (best >= 0) return key(probes[best]);
    Integer untyped = sampleBySignature.get(0);
    return untyped == null ? null : key(probes[untyped]);
  }

  /**
   * Named value that is not in the generated table: a bare number or fraction, probed per root,
   * or a project theme name (bg-brand-500). Theme names are a guess the official plugin does not
   * need to make, because it reads the project's theme: we assume the root's colour form when it
   * has one, otherwise the form Tailwind gives a var() value. Only the longest root is guessed for, and
   * only for a value starting with a letter, so inset-x-3.8 stays invalid instead of becoming inset + "x-3.8".
   */
  private Key namedKey(Root root, String value, String mod, String[] modifier, boolean mayGuess) {
    if (mod != null && value.matches("0|[1-9]\\d*") && mod.matches("0|[1-9]\\d*")) {
      int f = bareSamples.indexOf("3/7");
      return f < 0 ? null : key(root.bare()[f]);
    }
    int b = bareSamples.indexOf(value);
    if (b < 0) {
      // Tailwind accepts bare numbers only in canonical form (String(Number(v)) === v).
      if (value.matches("0|[1-9]\\d*")) b = bareSamples.indexOf("13");
      else if (value.matches("(0|[1-9]\\d*)\\.(25|5|75)")) b = bareSamples.indexOf("2.5");
      else if (value.matches("(0|[1-9]\\d*)\\.\\d*[1-9]")) b = bareSamples.indexOf("2.3");
      else if (value.matches("(0|[1-9]\\d*)(\\.\\d*[1-9])?%")) b = bareSamples.indexOf("75%");
    }
    if (b >= 0) return key(root.bare()[b]);
    char c0 = value.charAt(0);
    if (!mayGuess || !((c0 >= 'a' && c0 <= 'z') || (c0 >= 'A' && c0 <= 'Z'))) return null;
    int[] probes = modifier != null ? root.withModifier() : root.plain();
    Key k = colorSample >= 0 ? key(probes[colorSample]) : null;
    return k != null ? k : varSample >= 0 ? key(probes[varSample]) : null;
  }

  /** Port of Tailwind's modifier parser; returns {kind, value} or null if invalid. */
  private static String[] parseModifier(String e) {
    if (e.startsWith("[") && e.endsWith("]")) {
      String v = decode(e.substring(1, e.length() - 1));
      return v == null || v.isBlank() ? null : new String[] {"arbitrary", v};
    }
    if (e.startsWith("(") && e.endsWith(")")) {
      String v = e.substring(1, e.length() - 1);
      return !v.startsWith("--") || !balanced(v) ? null : new String[] {"arbitrary", "var(" + v + ")"};
    }
    return NAMED.matcher(e).matches() ? new String[] {"named", e} : null;
  }

  /** Port of Tailwind's root finder: whole string, then each prefix ending before a dash, longest first. */
  private static List<String[]> rootsOf(String e, java.util.function.Predicate<String> has) {
    List<String[]> out = new ArrayList<>();
    if (has.test(e)) out.add(new String[] {e, null});
    int r = e.lastIndexOf('-');
    while (r > 0) {
      String t = e.substring(0, r);
      if (has.test(t)) {
        String v = e.substring(r + 1);
        if (v.isEmpty() || (t.equals("@") && has.test("@"))) break;
        out.add(new String[] {t, v});
      }
      r = e.lastIndexOf('-', r - 1);
    }
    if (e.startsWith("@") && has.test("@")) out.add(new String[] {"@", e.substring(1)});
    return out;
  }

  // ---------------------------------------------------------------- variants

  private Variant parseVariant(String e) {
    if (e.length() >= 2 && e.startsWith("[") && e.endsWith("]")) {
      if (e.charAt(1) == '@' && e.contains("&")) return null;
      String r = decode(e.substring(1, e.length() - 1));
      if (r == null || r.isBlank()) return null;
      boolean relative = r.charAt(0) == '>' || r.charAt(0) == '+' || r.charAt(0) == '~';
      if (!relative && r.charAt(0) != '@' && !r.contains("&")) r = "&:is(" + r + ")";
      return new Variant(e, "arbitrary", null, r, relative, null, false, null, null);
    }
    List<String> parts = segment(e, '/');
    if (parts.size() > 2) return null;
    String n = parts.size() == 2 ? parts.get(1) : null;
    for (String[] rv : rootsOf(parts.get(0), variants::containsKey)) {
      String root = rv[0], p = rv[1];
      switch (variants.get(root).kind()) {
        case "static" -> {
          return p != null || n != null ? null : new Variant(e, "static", root, null, false, null, false, null, null);
        }
        case "functional" -> {
          String[] mod = n == null ? null : parseModifier(n);
          if (n != null && mod == null) return null;
          String modValue = mod == null ? null : mod[1];
          if (p == null) return new Variant(e, "functional", root, null, false, null, false, modValue, null);
          if (p.endsWith("]")) {
            if (!p.startsWith("[")) continue;
            String c = decode(p.substring(1, p.length() - 1));
            return c == null || c.isBlank() ? null
                : new Variant(e, "functional", root, null, false, c, true, modValue, null);
          }
          if (p.endsWith(")")) {
            if (!p.startsWith("(")) continue;
            String c = decode(p.substring(1, p.length() - 1));
            return c == null || c.isBlank() || !c.startsWith("--") ? null
                : new Variant(e, "functional", root, null, false, "var(" + c + ")", true, modValue, null);
          }
          if (!NAMED.matcher(p).matches()) continue;
          return new Variant(e, "functional", root, null, false, p, false, modValue, null);
        }
        case "compound" -> {
          if (p == null) return null;
          if (n != null && (root.equals("not") || root.equals("has") || root.equals("in"))) {
            p = p + "/" + n;
            n = null;
          }
          Variant inner = parseVariant(p);
          if (inner == null || !compoundsWith(root, inner)) return null;
          String[] mod = n == null ? null : parseModifier(n);
          if (n != null && mod == null) return null;
          return new Variant(e, "compound", root, null, false, null, false, mod == null ? null : mod[1], inner);
        }
        default -> {
          return null;
        }
      }
    }
    return null;
  }

  private boolean compoundsWith(String root, Variant inner) {
    VariantDef t = variants.get(root);
    int compounds = inner.kind().equals("arbitrary") ? selectorCompounds(inner.selector()) : variants.get(inner.root()).compounds();
    return t.kind().equals("compound") && compounds != 0 && t.compoundsWith() != 0 && (t.compoundsWith() & compounds) != 0;
  }

  private static int selectorCompounds(String s) {
    if (s.startsWith("@")) return s.startsWith("@media") || s.startsWith("@supports") || s.startsWith("@container") ? 1 : 0;
    return s.contains("::") ? 0 : 2;
  }

  /** The checks Tailwind's variant functions make when applied; failing ones drop the whole class. */
  private boolean applies(Variant v, int depth) {
    switch (v.kind()) {
      case "arbitrary":
        return !(v.relative() && depth == 0);
      case "compound":
        Variant in = v.inner();
        boolean relativeInner = in.kind().equals("arbitrary") && in.relative();
        switch (v.root()) {
          case "group", "peer" -> { if (relativeInner) return false; }
          case "not" -> { if (relativeInner || v.modifier() != null) return false; }
          case "has", "in" -> { if (v.modifier() != null) return false; }
          default -> { }
        }
        return applies(in, depth + 1);
      case "functional":
        switch (v.root()) {
          case "aria", "data" -> {
            if (v.value() == null || v.modifier() != null) return false;
            boolean ariaNamed = v.root().equals("aria") && !v.valueArbitrary();
            return isAttributeSelector("[" + v.root() + "-" + (ariaNamed ? v.value() + "=\"true\"" : quoteAttributeValue(v.value())) + "]");
          }
          case "supports" -> { return v.value() != null && v.modifier() == null; }
          case "nth", "nth-last", "nth-of-type", "nth-last-of-type" -> {
            return v.value() != null && v.modifier() == null && (v.valueArbitrary() || v.value().matches("0|[1-9]\\d{0,14}"));
          }
          case "min", "max", "@", "@min", "@max" -> { return groupValue(v) != null; }
          default -> { return true; }
        }
      default:
        return true;
    }
  }

  /** Port of Tailwind's quoting of data-/aria- values: a=b becomes a="b". */
  private static String quoteAttributeValue(String e) {
    if (!e.contains("=")) return e;
    List<String> parts = segment(e, '=');
    String name = parts.get(0), t = String.join("=", parts.subList(1, parts.size())).trim();
    if (!t.isEmpty() && (t.charAt(0) == '\'' || t.charAt(0) == '"')) return e;
    if (t.length() > 1 && t.charAt(t.length() - 2) == ' ' && "iIsS".indexOf(t.charAt(t.length() - 1)) >= 0) {
      return name + "=\"" + t.substring(0, t.length() - 2) + "\" " + t.charAt(t.length() - 1);
    }
    return name + "=\"" + t + "\"";
  }

  private static boolean isSpace(String e, int i) {
    if (i >= e.length()) return false;
    char c = e.charAt(i);
    return c == ' ' || c == '\t' || c == '\n' || c == '\r';
  }

  /** Port of Tailwind's attribute-selector parser, which rejects data-/aria- variants it cannot express. */
  private static boolean isAttributeSelector(String e) {
    int t = e.length() - 1, i = 1;
    while (isSpace(e, i)) i++;
    int r = i;
    for (; i < t; i++) {
      char d = e.charAt(i);
      if (d == '\\') { i++; continue; }
      if (d < 128 && !((d >= 'a' && d <= 'z') || (d >= 'A' && d <= 'Z') || (d >= '0' && d <= '9') || d == '-' || d == '_')) break;
    }
    if (r == i) return false;
    while (isSpace(e, i)) i++;
    if (i == t) return true;
    char l = e.charAt(i);
    if (l == '=') i++;
    else if ("~|^$*".indexOf(l) >= 0 && i + 1 < e.length() && e.charAt(i + 1) == '=') i += 2;
    else return false;
    while (isSpace(e, i)) i++;
    if (i == t) return false;
    l = e.charAt(i);
    if (l == '\'' || l == '"') {
      i++;
      for (int d = i; d < t; d++) {
        char m = e.charAt(d);
        if (m == l) i = d + 1;
        else if (m == '\\') d++;
      }
    } else {
      while (i < t && !isSpace(e, i)) i++;
    }
    while (isSpace(e, i)) i++;
    if (i == t) return true;
    if ("iIsS".indexOf(e.charAt(i)) < 0) return false;
    i++;
    while (isSpace(e, i)) i++;
    return i == t;
  }

  /** The breakpoint or container width a min/max/@ variant resolves to, as Tailwind's comparator sees it. */
  private String groupValue(Variant v) {
    boolean container = v.root().startsWith("@");
    String val = null;
    if (v.kind().equals("static")) {
      val = container ? null : breakpoints.get(v.root());
    } else if (v.kind().equals("functional")) {
      if (v.value() == null || (!container && v.modifier() != null)) return null;
      val = v.valueArbitrary() ? v.value() : (container ? containers : breakpoints).get(v.value());
    }
    return val == null || val.contains("var(") ? null : val;
  }

  /** Port of Tailwind's Variants.compare. */
  private int compareVariants(Variant a, Variant b) {
    if (a.raw().equals(b.raw())) return 0;
    boolean aa = a.kind().equals("arbitrary"), ba = b.kind().equals("arbitrary");
    if (aa && ba) return Integer.signum(a.selector().compareTo(b.selector()));
    if (aa) return 1;
    if (ba) return -1;
    VariantDef da = variants.get(a.root()), db = variants.get(b.root());
    if (da.order() != db.order()) return Integer.compare(da.order(), db.order());
    if (a.kind().equals("compound") && b.kind().equals("compound")) {
      int c = compareVariants(a.inner(), b.inner());
      if (c != 0) return c;
      if (a.modifier() != null && b.modifier() != null) return Integer.signum(a.modifier().compareTo(b.modifier()));
      return a.modifier() != null ? 1 : b.modifier() != null ? -1 : 0;
    }
    if (da.grouped()) {
      boolean asc = !(a.root().equals("max") || a.root().equals("@max"));
      String w = groupValue(a), x = groupValue(b);
      if (w == null) return asc ? -1 : 1;
      if (x == null) return asc ? 1 : -1;
      return compareWidths(w, x, asc);
    }
    if (!a.root().equals(b.root())) return Integer.signum(a.root().compareTo(b.root()));
    if (a.value() == null) return b.value() == null ? 0 : -1;
    if (b.value() == null || (a.valueArbitrary() && !b.valueArbitrary())) return 1;
    if (!a.valueArbitrary() && b.valueArbitrary()) return -1;
    return Integer.signum(a.value().compareTo(b.value()));
  }

  /** Port of Tailwind's breakpoint comparison: by unit (or function name) first, then numerically. */
  private static int compareWidths(String e, String i, boolean asc) {
    if (e.equals(i)) return 0;
    int t = e.indexOf('('), n = i.indexOf('(');
    String s = t == -1 ? e.replaceAll("[\\d.]+", "") : e.substring(0, t);
    String l = n == -1 ? i.replaceAll("[\\d.]+", "") : i.substring(0, n);
    int c = Integer.signum(s.compareTo(l));
    if (c != 0) return c;
    double p = asc ? parseFloat(e) - parseFloat(i) : parseFloat(i) - parseFloat(e);
    if (Double.isNaN(p)) return e.compareTo(i) < 0 ? -1 : 1;
    return p < 0 ? -1 : p > 0 ? 1 : 0;
  }

  private static final Pattern FLOAT_PREFIX = Pattern.compile("^\\s*[+-]?(\\d+\\.?\\d*|\\.\\d+)([eE][+-]?\\d+)?");

  private static double parseFloat(String s) {
    java.util.regex.Matcher m = FLOAT_PREFIX.matcher(s);
    return m.find() ? Double.parseDouble(m.group().trim()) : Double.NaN;
  }

  // ---------------------------------------------------------------- arbitrary values

  /** Top-level split that respects (), [], {} and quotes, like Tailwind's segment(). */
  static List<String> segment(String e, char sep) {
    List<String> out = new ArrayList<>();
    char[] stack = new char[e.length() + 1];
    int depth = 0, last = 0, n = e.length();
    for (int i = 0; i < n; i++) {
      char c = e.charAt(i);
      if (depth == 0 && c == sep) {
        out.add(e.substring(last, i));
        last = i + 1;
        continue;
      }
      switch (c) {
        case '\\' -> i++;
        case '\'', '"' -> {
          while (++i < n) {
            char q = e.charAt(i);
            if (q == '\\') { i++; continue; }
            if (q == c) break;
          }
        }
        case '(' -> stack[depth++] = ')';
        case '[' -> stack[depth++] = ']';
        case '{' -> stack[depth++] = '}';
        case ')', ']', '}' -> { if (depth > 0 && c == stack[depth - 1]) depth--; }
        default -> { }
      }
    }
    out.add(e.substring(last));
    return out;
  }

  /** Port of Tailwind's check that an arbitrary value has balanced brackets and no top-level ';'. */
  private static boolean balanced(String e) {
    char[] stack = new char[e.length() + 1];
    int depth = 0, n = e.length();
    for (int t = 0; t < n; t++) {
      char c = e.charAt(t);
      switch (c) {
        case '\\' -> t++;
        case '\'', '"' -> {
          while (++t < n) {
            char s = e.charAt(t);
            if (s == '\\') { t++; continue; }
            if (s == c) break;
          }
        }
        case '(' -> stack[depth++] = ')';
        case '[' -> stack[depth++] = ']';
        case ']', '}', ')' -> {
          if (depth == 0) return false;
          if (c == stack[depth - 1]) depth--;
          else if (c != '}') return false;
        }
        case ';' -> { if (depth == 0) return false; }
        default -> { }
      }
    }
    return depth == 0;
  }

  /**
   * Tailwind's arbitrary-value decoding: underscores become spaces (an escaped one stays), except
   * inside url() and the first argument of var()/theme(). shortcut: skips Tailwind's re-spacing of
   * math operators inside calc(); that only matters when two arbitrary variants differ there.
   */
  static String decode(String e) {
    if (!balanced(e)) return null;
    StringBuilder out = new StringBuilder(e.length());
    List<String> fns = new ArrayList<>();
    List<Boolean> firstArg = new ArrayList<>();
    int wordStart = 0;
    for (int i = 0; i < e.length(); i++) {
      char c = e.charAt(i);
      String fn = fns.isEmpty() ? "" : fns.get(fns.size() - 1);
      boolean keep = fn.equals("url") || fn.endsWith("_url")
          || ((fn.equals("var") || fn.endsWith("_var") || fn.equals("theme") || fn.endsWith("_theme")) && firstArg.get(firstArg.size() - 1));
      if (c == '\\' && i + 1 < e.length() && e.charAt(i + 1) == '_') {
        out.append('_');
        i++;
      } else if (c == '(') {
        fns.add(e.substring(wordStart, i));
        firstArg.add(true);
        out.append(c);
        wordStart = i + 1;
        continue;
      } else if (c == ')') {
        if (!fns.isEmpty()) {
          fns.remove(fns.size() - 1);
          firstArg.remove(firstArg.size() - 1);
        }
        out.append(c);
      } else if (c == ',' || (c == '_' && !keep)) {
        if (!firstArg.isEmpty()) firstArg.set(firstArg.size() - 1, false);
        out.append(c == '_' ? ' ' : c);
      } else {
        out.append(c);
        continue;
      }
      wordStart = i + 1;
    }
    return out.toString();
  }

  // Port of Tailwind's inferDataType checks; each sets one bit of a value's type signature.
  private static final String NUM = "[+-]?\\d*\\.?\\d+(?:[eE][+-]?\\d+)?";
  private static final Pattern IS_NUMBER = Pattern.compile(NUM);
  private static final Pattern IS_PERCENT = Pattern.compile(NUM + "%");
  private static final Pattern IS_RATIO = Pattern.compile(NUM + "\\s*/\\s*" + NUM);
  private static final Pattern IS_LENGTH = Pattern.compile(NUM + "(cm|mm|Q|in|pc|pt|px|em|ex|ch|cap|ic|rem|rex|rch|rcap|ric|lh|rlh"
      + "|vw|vh|vmin|vmax|vb|vi|svw|svh|svi|svb|svmin|svmax|lvw|lvh|lvi|lvb|lvmin|lvmax|dvw|dvh|dvi|dvb|dvmin|dvmax"
      + "|cqw|cqh|cqi|cqb|cqmin|cqmax)");
  private static final Pattern SPACING_FN = Pattern.compile("^--spacing\\(", Pattern.CASE_INSENSITIVE);
  private static final Pattern IS_ANGLE = Pattern.compile(NUM + "(deg|rad|grad|turn)");
  private static final Pattern IS_VECTOR = Pattern.compile(NUM + " +" + NUM + " +" + NUM);
  private static final Pattern COLOR_FN = Pattern.compile("^(rgba?|hsla?|hwb|color|(ok)?(lab|lch)|light-dark|color-mix|--alpha)\\(", Pattern.CASE_INSENSITIVE);
  private static final Pattern GRADIENT = Pattern.compile("^(repeating-)?(conic|linear|radial)-gradient\\(");
  private static final Pattern IMAGE_FN = Pattern.compile("^(?:element|image|cross-fade|image-set)\\(");
  private static final List<String> MATH = List.of("calc", "min", "max", "clamp", "mod", "rem", "sin", "cos", "tan", "asin",
      "acos", "atan", "atan2", "pow", "sqrt", "hypot", "log", "exp", "round");
  private static final Set<String> NAMED_COLORS = Set.of(("black silver gray white maroon red purple fuchsia green lime olive yellow navy "
      + "blue teal aqua aliceblue antiquewhite aquamarine azure beige bisque blanchedalmond blueviolet brown burlywood cadetblue "
      + "chartreuse chocolate coral cornflowerblue cornsilk crimson cyan darkblue darkcyan darkgoldenrod darkgray darkgreen darkgrey "
      + "darkkhaki darkmagenta darkolivegreen darkorange darkorchid darkred darksalmon darkseagreen darkslateblue darkslategray "
      + "darkslategrey darkturquoise darkviolet deeppink deepskyblue dimgray dimgrey dodgerblue firebrick floralwhite forestgreen "
      + "gainsboro ghostwhite gold goldenrod grey greenyellow honeydew hotpink indianred indigo ivory khaki lavender lavenderblush "
      + "lawngreen lemonchiffon lightblue lightcoral lightcyan lightgoldenrodyellow lightgray lightgreen lightgrey lightpink "
      + "lightsalmon lightseagreen lightskyblue lightslategray lightslategrey lightsteelblue lightyellow limegreen linen magenta "
      + "mediumaquamarine mediumblue mediumorchid mediumpurple mediumseagreen mediumslateblue mediumspringgreen mediumturquoise "
      + "mediumvioletred midnightblue mintcream mistyrose moccasin navajowhite oldlace olivedrab orange orangered orchid "
      + "palegoldenrod palegreen paleturquoise palevioletred papayawhip peachpuff peru pink plum powderblue rebeccapurple "
      + "rosybrown royalblue saddlebrown salmon sandybrown seagreen seashell sienna skyblue slateblue slategray slategrey snow "
      + "springgreen steelblue tan thistle tomato turquoise violet wheat whitesmoke yellowgreen transparent currentcolor canvas "
      + "canvastext linktext visitedtext activetext buttonface buttontext buttonborder field fieldtext highlight highlighttext "
      + "selecteditem selecteditemtext mark marktext graytext accentcolor accentcolortext").split(" "));
  private static final Set<String> GENERIC_NAMES = Set.of("serif", "sans-serif", "monospace", "cursive", "fantasy", "system-ui",
      "ui-serif", "ui-sans-serif", "ui-monospace", "ui-rounded", "math", "emoji", "fangsong");
  private static final Set<String> ABSOLUTE_SIZES = Set.of("xx-small", "x-small", "small", "medium", "large", "x-large", "xx-large", "xxx-large");

  private static final String[] TYPE_ORDER = {"color", "length", "percentage", "ratio", "number", "integer", "url", "position",
      "bg-size", "line-width", "image", "family-name", "generic-name", "absolute-size", "relative-size", "angle", "vector"};
  private static final int VAR_BIT = 1 << TYPE_ORDER.length;

  private static int signature(String v) {
    if (v.startsWith("var(")) return VAR_BIT;
    int sig = 0;
    for (int i = 0; i < TYPE_ORDER.length; i++) if (isType(TYPE_ORDER[i], v)) sig |= 1 << i;
    return sig;
  }

  private static boolean isMath(String e) {
    if (e.indexOf('(') == -1) return false;
    for (String m : MATH) if (e.contains(m + "(")) return true;
    return false;
  }

  private static boolean isLength(String e) {
    return IS_LENGTH.matcher(e).matches() || SPACING_FN.matcher(e).find() || isMath(e);
  }

  private static boolean isPercent(String e) {
    return IS_PERCENT.matcher(e).matches() || isMath(e);
  }

  private static boolean isNumber(String e) {
    return IS_NUMBER.matcher(e).matches() || isMath(e);
  }

  private static boolean isType(String type, String e) {
    switch (type) {
      case "color": return (!e.isEmpty() && e.charAt(0) == '#') || COLOR_FN.matcher(e).find() || NAMED_COLORS.contains(e.toLowerCase(Locale.ROOT));
      case "length": return isLength(e);
      case "percentage": return isPercent(e);
      case "ratio": return IS_RATIO.matcher(e).matches() || isMath(e);
      case "number": return isNumber(e);
      case "integer": return e.matches("0|[1-9]\\d{0,14}");
      case "url": return e.startsWith("url(") && e.endsWith(")") && e.indexOf('\n') < 0;
      case "position": {
        int t = 0;
        for (String r : segment(e, ' ')) {
          if (r.equals("center") || r.equals("top") || r.equals("right") || r.equals("bottom") || r.equals("left")) { t++; continue; }
          if (r.startsWith("var(")) continue;
          if (isLength(r) || isPercent(r)) { t++; continue; }
          return false;
        }
        return t > 0;
      }
      case "bg-size": {
        int t = 0;
        for (String r : segment(e, ',')) {
          if (r.equals("cover") || r.equals("contain")) { t++; continue; }
          List<String> s = segment(r, ' ');
          if (s.size() != 1 && s.size() != 2) return false;
          if (s.stream().allMatch(m -> m.equals("auto") || isLength(m) || isPercent(m))) t++;
        }
        return t > 0;
      }
      case "line-width":
        return segment(e, ' ').stream().allMatch(t -> isLength(t) || isNumber(t) || t.equals("thin") || t.equals("medium") || t.equals("thick"));
      case "image": {
        int t = 0;
        for (String r : segment(e, ',')) {
          if (r.startsWith("var(")) continue;
          if ((r.startsWith("url(") && r.endsWith(")")) || GRADIENT.matcher(r).find() || IMAGE_FN.matcher(r).find()) { t++; continue; }
          return false;
        }
        return t > 0;
      }
      case "family-name": {
        int t = 0;
        for (String r : segment(e, ',')) {
          if (!r.isEmpty() && isDigit(r.charAt(0))) return false;
          if (!r.startsWith("var(")) t++;
        }
        return t > 0;
      }
      case "generic-name": return GENERIC_NAMES.contains(e);
      case "absolute-size": return ABSOLUTE_SIZES.contains(e);
      case "relative-size": return e.equals("larger") || e.equals("smaller");
      case "angle": return IS_ANGLE.matcher(e).matches();
      case "vector": return IS_VECTOR.matcher(e).matches();
      default: return false;
    }
  }
}
