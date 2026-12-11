package io.github.aaronheno.tailwindsorter;

import com.intellij.testFramework.fixtures.BasePlatformTestCase;

public class SortClassesActionTest extends BasePlatformTestCase {
  private void sort(String before, String after) {
    myFixture.configureByText("a.html", before);
    myFixture.performEditorAction("TailwindSorter.Sort");
    myFixture.checkResult(after);
  }

  public void testSortsWholeFile() {
    sort("<div class=\"p-4 flex\"><span class='p-2 grid'></span></div>",
        "<div class=\"flex p-4\"><span class='grid p-2'></span></div>");
  }

  public void testSortsOnlyInsideSelection() {
    sort("<a class=\"p-4 flex\"></a><selection><b class=\"p-2 grid\"></b></selection>",
        "<a class=\"p-4 flex\"></a><selection><b class=\"grid p-2\"></b></selection>");
  }

  public void testLeavesTemplateExpressionsAlone() {
    sort("<div class=\"p-4 {{ $x }} flex\"></div>", "<div class=\"p-4 {{ $x }} flex\"></div>");
  }

  public void testUndoRestoresOriginalInOneStep() {
    myFixture.configureByText("a.html", "<div class=\"p-4 flex\"></div><div class=\"mt-2 block\"></div>");
    myFixture.performEditorAction("TailwindSorter.Sort");
    myFixture.checkResult("<div class=\"flex p-4\"></div><div class=\"mt-2 block\"></div>");
    myFixture.performEditorAction("$Undo");
    myFixture.checkResult("<div class=\"p-4 flex\"></div><div class=\"mt-2 block\"></div>");
  }
}
