package io.github.aaronheno.tailwindsorter;

import com.intellij.openapi.actionSystem.ActionUpdateThread;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.actionSystem.CommonDataKeys;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.editor.SelectionModel;
import com.intellij.openapi.project.Project;
import io.github.aaronheno.tailwindsorter.core.SourceSorter;
import java.util.List;

public final class SortClassesAction extends AnAction {
  @Override
  public ActionUpdateThread getActionUpdateThread() {
    return ActionUpdateThread.BGT;
  }

  @Override
  public void update(AnActionEvent e) {
    Editor editor = e.getData(CommonDataKeys.EDITOR);
    e.getPresentation().setEnabledAndVisible(
        e.getProject() != null && editor != null && editor.getDocument().isWritable());
  }

  @Override
  public void actionPerformed(AnActionEvent e) {
    Project project = e.getProject();
    Editor editor = e.getData(CommonDataKeys.EDITOR);
    if (project == null || editor == null) return;
    Document doc = editor.getDocument();
    SelectionModel sel = editor.getSelectionModel();
    int from = sel.hasSelection() ? sel.getSelectionStart() : 0;
    int to = sel.hasSelection() ? sel.getSelectionEnd() : doc.getTextLength();
    List<SourceSorter.Edit> edits = SourceSorter.edits(doc.getImmutableCharSequence()).stream()
        .filter(x -> x.start() >= from && x.end() <= to)
        .toList();
    if (edits.isEmpty()) return;
    WriteCommandAction.runWriteCommandAction(project, "Sort Tailwind Classes", null, () -> {
      // Last edit first, so earlier offsets stay valid.
      for (int i = edits.size() - 1; i >= 0; i--) {
        SourceSorter.Edit x = edits.get(i);
        doc.replaceString(x.start(), x.end(), x.replacement());
      }
    });
  }
}
