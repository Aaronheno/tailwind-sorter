package io.github.aaronheno.tailwindsorter.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.util.List;
import org.junit.Test;

public class SourceSorterTest {
  private static String apply(String text) {
    List<SourceSorter.Edit> edits = SourceSorter.edits(text);
    StringBuilder b = new StringBuilder(text);
    for (int i = edits.size() - 1; i >= 0; i--) {
      SourceSorter.Edit e = edits.get(i);
      b.replace(e.start(), e.end(), e.replacement());
    }
    return b.toString();
  }

  @Test
  public void doubleQuotedValueOffsetsCoverTheValueOnly() {
    String text = "<div class=\"p-4 flex\"></div>";
    List<SourceSorter.Edit> edits = SourceSorter.edits(text);
    assertEquals(List.of(new SourceSorter.Edit(12, 20, "flex p-4")), edits);
  }

  @Test
  public void singleQuotesAndClassName() {
    assertEquals("<a class='flex p-4'></a>", apply("<a class='p-4 flex'></a>"));
    assertEquals("<A className=\"flex p-4\" />", apply("<A className=\"p-4 flex\" />"));
  }

  @Test
  public void multipleAttributesAreAscendingAndNonOverlapping() {
    String text = "<div class=\"p-4 flex\">\n  <span class='p-2 block'>x</span>\n</div>\n<style>.b { @apply p-2 flex; }</style>";
    List<SourceSorter.Edit> edits = SourceSorter.edits(text);
    assertEquals(3, edits.size());
    for (int i = 1; i < edits.size(); i++) assertTrue(edits.get(i - 1).end() <= edits.get(i).start());
    assertEquals("<div class=\"flex p-4\">\n  <span class='block p-2'>x</span>\n</div>\n<style>.b { @apply flex p-2; }</style>",
        apply(text));
  }

  @Test
  public void applyKeepsImportantLast() {
    assertEquals(".btn {\n  @apply flex p-4 !important;\n}", apply(".btn {\n  @apply p-4 flex !important;\n}"));
  }

  @Test
  public void templatedValuesAreSkipped() {
    for (String v : List.of("p-4 {{ $x }} flex", "p-4 {% if a %}x{% endif %} flex", "<%= c %> p-4 flex", "<?= $c ?> p-4 flex",
        "p-4 ${x} flex", "p-4 #{x} flex", "@if($a) p-4 @endif flex", "@class(['p-4']) flex", "p-4 @Model.Css flex",
        "p-4 $cls flex", "p-4 flex $active", "p-4 text-$color flex", "p-4 hover:$x flex", "p-4 [&_$x]:p-1 flex")) {
      assertEquals(v, List.of(), SourceSorter.edits("<div class=\"" + v + "\"></div>"));
    }
  }

  @Test
  public void shellCommandSubstitutionIsLeftAlone() {
    for (String span : List.of("<span class=\"font-bold text-$(color_of \"$s\")\">", "<span class=\"badge text-$(color_of \"$s\")\">",
        "<span class=\"p-4 x-$(pick p-4 p-2) flex\">")) {
      String text = "cat <<EOF\n" + span + "x</span>\nEOF\n";
      assertEquals(text, List.of(), SourceSorter.edits(text));
    }
  }

  @Test
  public void dollarSignsThatAreNotVariablesStillSort() {
    assertEquals("<div class=\"flex p-4 before:content-['$']\">", apply("<div class=\"p-4 before:content-['$'] flex\">"));
    assertEquals("<div class=\"p-4\\$ flex\">", apply("<div class=\"flex p-4\\$\">")); // not a Tailwind class: goes first
  }

  @Test
  public void textAfterApplyThatIsNotAClassListIsLeftAlone() {
    for (String text : List.of(
        "// Tailwind's @apply is not used here\nconst base = 1;\n",
        "const msg = \"use @apply flex p-4 hidden here\";\n",
        ".a {\n  /* we used to @apply p-4 here */\n  color: red;\n}\n",
        "Use @apply sparingly.\nIt hides the utilities\nfrom readers\n",
        ".btn\n  @apply p-4 flex\n  color: red\n")) {
      assertEquals(text, List.of(), SourceSorter.edits(text));
    }
    assertEquals(".btn {\n  @apply flex p-4;\n}", apply(".btn {\n  @apply p-4\n    flex;\n}"));
  }

  @Test
  public void codeThatBuildsAClassAttributeIsLeftAlone() {
    for (String text : List.of("s = '<i class=\"' + hidden + '\">';\n", "html = ' class=\"'  # open\nx = \"foo\"\n")) {
      assertEquals(text, List.of(), SourceSorter.edits(text));
    }
  }

  @Test
  public void containerQueryClassesAreNotTemplates() {
    assertEquals("<div class=\"@container flex @md:block\"></div>", apply("<div class=\"@md:block flex @container\"></div>"));
  }

  @Test
  public void boundAttributesAndUnchangedListsProduceNoEdit() {
    assertEquals(List.of(), SourceSorter.edits("<div :class=\"p-4 flex\" class=\"flex p-4\" x-bind:class='p-4 flex'></div>"));
  }
}
