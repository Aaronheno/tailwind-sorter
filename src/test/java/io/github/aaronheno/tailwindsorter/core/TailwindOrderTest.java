package io.github.aaronheno.tailwindsorter.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import org.junit.Test;

public class TailwindOrderTest {
  private static final TailwindOrder ORDER = TailwindOrder.bundled();

  private static void assertParity(String resource) throws IOException {
    List<ParityHarness.Case> cases;
    try (InputStream in = TailwindOrderTest.class.getResourceAsStream(resource)) {
      cases = ParityHarness.read(in);
    }
    assertTrue(resource + " has too few cases", cases.size() >= 1000);
    List<String> failed = ParityHarness.failures(cases);
    // Measured 100% on both files with tailwindcss 4.3.5 / prettier-plugin-tailwindcss 0.8.1.
    assertEquals(resource + " failures, first: " + failed.stream().limit(5).toList(), 0, failed.size());
  }

  @Test
  public void matchesPrettierPluginOnGoldenFixtures() throws IOException {
    assertParity("/parity.tsv");
  }

  @Test
  public void matchesPrettierPluginOnHoldoutFixtures() throws IOException {
    assertParity("/parity-holdout.tsv");
  }

  @Test
  public void unknownClassesFirstEllipsisLastDuplicatesOfKnownRemoved() {
    assertEquals("btn btn flex p-4 ...", ORDER.sortClassList(" p-4  btn\n flex ... p-4 btn "));
  }

  @Test
  public void variantsAndArbitraryValues() {
    assertEquals("p-4 text-[14px] text-[#333] hover:bg-red-500/50 md:flex",
        ORDER.sortClassList("md:flex text-[#333] hover:bg-red-500/50 text-[14px] p-4"));
  }

  @Test
  public void templateBracesAreLeftAlone() {
    assertEquals("p-4 {{ x }} flex", ORDER.sortClassList("p-4 {{ x }} flex"));
  }

  @Test
  public void customThemeNameIsGuessedAsColour() {
    // The official plugin only knows bg-brand-500 from the project's theme; we guess it is a colour.
    // Expected output checked against the plugin with a stylesheet defining --color-brand-500.
    assertEquals("bg-brand-500 p-4 text-white", ORDER.sortClassList("text-white bg-brand-500 p-4"));
  }
}
