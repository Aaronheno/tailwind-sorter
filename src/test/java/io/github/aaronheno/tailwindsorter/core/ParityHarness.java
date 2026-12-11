package io.github.aaronheno.tailwindsorter.core;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Runs parity fixtures without JUnit: java -cp out/main;out/test;src/main/resources
 * io.github.aaronheno.tailwindsorter.core.ParityHarness src/test/resources/parity.tsv [maxFailuresShown]
 */
public final class ParityHarness {
  record Case(String input, String expected) {}

  static List<Case> read(InputStream in) throws IOException {
    List<Case> out = new ArrayList<>();
    BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
    for (String line; (line = r.readLine()) != null; ) {
      if (line.isEmpty() || line.startsWith("#")) continue;
      int tab = line.indexOf('\t');
      out.add(new Case(unescape(line.substring(0, tab)), line.substring(tab + 1)));
    }
    return out;
  }

  static String unescape(String s) {
    StringBuilder b = new StringBuilder(s.length());
    for (int i = 0; i < s.length(); i++) {
      char c = s.charAt(i);
      if (c != '\\' || i + 1 == s.length()) {
        b.append(c);
        continue;
      }
      char n = s.charAt(++i);
      b.append(switch (n) {
        case 't' -> '\t';
        case 'n' -> '\n';
        case 'r' -> '\r';
        default -> n;
      });
    }
    return b.toString();
  }

  /** Failing cases of a fixture list. */
  static List<String> failures(List<Case> cases) {
    TailwindOrder order = TailwindOrder.bundled();
    List<String> failed = new ArrayList<>();
    for (Case c : cases) {
      String got = order.sortClassList(c.input());
      if (!got.equals(c.expected())) failed.add("expected " + c.expected() + "\n     got " + got);
    }
    return failed;
  }

  public static void main(String[] args) throws IOException {
    int show = args.length > 1 ? Integer.parseInt(args[1]) : 20;
    List<Case> cases;
    try (InputStream in = Files.newInputStream(Path.of(args[0]))) {
      cases = read(in);
    }
    long t0 = System.nanoTime();
    List<String> failed = failures(cases);
    long ms = (System.nanoTime() - t0) / 1_000_000;
    for (int i = 0; i < Math.min(show, failed.size()); i++) System.out.println(failed.get(i) + "\n");
    System.out.printf("%s: %d/%d pass (%.2f%%), %d ms%n", args[0], cases.size() - failed.size(), cases.size(),
        100.0 * (cases.size() - failed.size()) / cases.size(), ms);
  }
}
