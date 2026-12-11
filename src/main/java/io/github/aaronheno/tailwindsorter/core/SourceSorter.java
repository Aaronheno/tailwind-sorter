package io.github.aaronheno.tailwindsorter.core;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Finds class lists in any text by scanning (no language parsing) and returns the edits that sort them:
 * static class / className attribute values and CSS {@code @apply} rules.
 */
public final class SourceSorter {
  public record Edit(int start, int end, String replacement) {}

  // Preceded by whitespace so :class, x-bind:class, [class] and el.className are left alone.
  private static final Pattern ATTRIBUTE = Pattern.compile("(?<=\\s)(?:class|className)\\s*=\\s*([\"'])");
  private static final Pattern APPLY = Pattern.compile("(?<![\\w@-])@apply(?=\\s)");
  private static final Pattern IMPORTANT = Pattern.compile("\\s+!important\\s*$");
  private static final Pattern DIRECTIVE = Pattern.compile("(?:^|\\s)@[A-Za-z_]\\w*\\s*\\(");
  private static final Pattern VARIABLE = Pattern.compile("\\$[A-Za-z_(]");
  private static final String QUOTES = "'\"`";

  private SourceSorter() {}

  /** Non-overlapping, ascending by start; only class lists whose text actually changes. */
  public static List<Edit> edits(CharSequence text) {
    TailwindOrder order = TailwindOrder.bundled();
    String s = text.toString();
    List<Edit> found = new ArrayList<>();

    Matcher m = ATTRIBUTE.matcher(s);
    int from = 0;
    while (from < s.length() && m.find(from)) {
      int start = m.end();
      int end = s.indexOf(m.group(1).charAt(0), start);
      if (end < 0) break;
      from = end + 1;
      String value = s.substring(start, end);
      if (value.isBlank() || isTemplated(value)) continue;
      String sorted = order.sortClassList(value);
      if (!sorted.equals(value)) found.add(new Edit(start, end, sorted));
    }

    m = APPLY.matcher(s);
    while (m.find()) {
      int i = m.end();
      while (i < s.length() && Character.isWhitespace(s.charAt(i))) i++;
      int end = i;
      while (end < s.length() && ";}{".indexOf(s.charAt(end)) < 0) end++;
      if (end < s.length() && s.charAt(end) == '{') continue; // #{...} interpolation or a nested block
      while (end > i && Character.isWhitespace(s.charAt(end - 1))) end--;
      String params = s.substring(i, end);
      if (params.isEmpty() || isTemplated(params)) continue;
      String sorted = sortApply(order, params);
      if (!sorted.equals(params)) found.add(new Edit(i, end, sorted));
    }

    found.sort(Comparator.comparingInt(Edit::start));
    List<Edit> out = new ArrayList<>();
    for (Edit e : found) {
      if (out.isEmpty() || e.start() >= out.get(out.size() - 1).end()) out.add(e);
    }
    return out;
  }

  /** Like the Prettier plugin: a trailing !important stays last, the rest is sorted. */
  private static String sortApply(TailwindOrder order, String params) {
    Matcher imp = IMPORTANT.matcher(params);
    boolean important = imp.find();
    String list = important ? params.substring(0, imp.start()) : params;
    // "@apply" in a comment, a string or prose runs on into code or words: only sort lists Tailwind knows in full.
    if (!order.recognisesAll(list)) return params;
    return order.sortClassList(list) + (important ? " !important" : "");
  }

  /**
   * Values holding template code are never touched. Braces cover {{ }}, {% %}, ${ }, #{ } and
   * Svelte/Astro {expr}; '<' covers <% %> and <? ?>. An '@' token is only Tailwind when it is
   * {@code @container...} or carries a variant colon ({@code @md:flex}); anything else starting
   * with '@' is a Blade directive ({@code @if(}, {@code @class(}) or Razor code ({@code @Model.Css}).
   * A '$' before a letter, '_' or '(' anywhere in the value is a brace-less variable (PHP, Kotlin, Groovy, Perl) or a
   * shell substitution, as is a token starting with '$' ($1). A real class holding such text (content-['$USD']) is
   * left unsorted too, which is safe.
   */
  static boolean isTemplated(String v) {
    if (v.indexOf('{') >= 0 || v.indexOf('}') >= 0 || v.indexOf('<') >= 0) return true;
    if (DIRECTIVE.matcher(v).find() || VARIABLE.matcher(v).find()) return true;
    for (String token : v.trim().split("\\s+")) {
      if (token.startsWith("@") && !token.startsWith("@container") && token.indexOf(':') < 0) return true;
      if (token.startsWith("$")) return true;
      // Code that builds the attribute, such as '<i class="' + cls + '">': no class starts or ends with a quote.
      if (!token.isEmpty() && (QUOTES.indexOf(token.charAt(0)) >= 0 || QUOTES.indexOf(token.charAt(token.length() - 1)) >= 0)) return true;
    }
    return false;
  }
}
