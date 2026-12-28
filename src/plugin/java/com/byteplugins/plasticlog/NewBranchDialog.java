package com.byteplugins.plasticlog;

import com.byteplugins.plasticlog.core.Branches;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.DialogWrapper;
import com.intellij.openapi.ui.ValidationInfo;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.ui.components.JBCheckBox;
import com.intellij.ui.components.JBLabel;
import com.intellij.ui.components.JBTextField;
import com.intellij.util.ui.FormBuilder;
import com.intellij.util.ui.JBDimension;

import java.awt.Dimension;
import java.util.Collection;
import java.util.List;
import javax.swing.JComponent;
import javax.swing.JPanel;

/** A branch in Plastic lives below another one and starts at any changeset. */
final class NewBranchDialog extends DialogWrapper {
    private final String parent;
    private final String start;
    private final Collection<String> existing;
    private final JBTextField name = new JBTextField();
    private final JBCheckBox switchTo = new JBCheckBox("Switch to the new branch", true);

    private NewBranchDialog(Project project, String parent, String start, Collection<String> existing) {
        super(project);
        this.parent = parent;
        this.start = start;
        this.existing = existing;
        setTitle("New Branch");
        setOKButtonText("Create");
        init();
    }

    static NewBranchDialog create(Project project, String parent, int base, Collection<String> existing) {
        return new NewBranchDialog(project, parent, "changeset " + base, existing);
    }

    /** {@code base}: the changeset the branch starts at. */
    static void ask(Project project, VirtualFile root, String parent, int base, Collection<String> existing) {
        NewBranchDialog d = create(project, parent, base, existing);
        if (d.showAndGet()) BranchOperations.of(project).create(root, parent, d.name.getText(), base, d.switchTo.isSelected());
    }

    @Override
    protected JComponent createCenterPanel() {
        JPanel form = FormBuilder.createFormBuilder()
                .addLabeledComponent("Below:", new JBLabel(parent))
                .addLabeledComponent("Starts at:", new JBLabel(start))
                .addLabeledComponent("Name:", name)
                .addComponent(switchTo)
                .getPanel();
        form.setMinimumSize(new JBDimension(420, 0));
        form.setPreferredSize(new Dimension(Math.max(form.getPreferredSize().width, form.getMinimumSize().width), form.getPreferredSize().height));
        return form;
    }

    @Override
    public JComponent getPreferredFocusedComponent() {
        return name;
    }

    @Override
    protected List<ValidationInfo> doValidateAll() {
        String problem = Branches.problem(name.getText());
        if (problem == null && existing.stream().anyMatch((parent + "/" + name.getText())::equalsIgnoreCase)) problem = "This branch already exists";
        return problem == null ? List.of() : List.of(new ValidationInfo(problem, name));
    }
}
