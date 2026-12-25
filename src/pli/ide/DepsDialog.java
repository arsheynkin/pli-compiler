package pli.ide;

import pli.compiler.Deps;

import javax.swing.*;
import javax.swing.filechooser.FileNameExtensionFilter;
import java.awt.*;
import java.awt.datatransfer.DataFlavor;
import java.awt.event.KeyEvent;
import java.io.File;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * Edits the dependencies of a PL/I program: the source files, object libraries and folders where
 * the external procedures it calls are looked for (pli.compiler.Deps).
 */
final class DepsDialog extends JDialog {
    private final DefaultListModel<Path> model = new DefaultListModel<>();
    private final JList<Path> list = new JList<>(model);
    private final JTextArea details = new JTextArea(7, 50);
    private final Path baseDir;
    private final Supplier<Map<String, String>> checker;
    private boolean accepted;
    private File lastDir;

    /**
     * deps: the current list; baseDir: the program's folder (null if unsaved); checker: compiles the
     * program with the listed dependencies and returns each external procedure and where it was
     * found (it throws IllegalStateException with the compiler's message if that fails).
     */
    DepsDialog(Frame owner, String program, List<Path> deps, Path baseDir, File startDir,
               java.util.function.Function<List<Path>, Map<String, String>> check) {
        super(owner, "Dependencies of " + program, true);
        this.baseDir = baseDir;
        this.lastDir = startDir;
        this.checker = () -> check.apply(current());
        for (Path p : deps) model.addElement(p);

        JLabel intro = new JLabel("<html><body style='width:600px'>Where the external procedures that <b>" + esc(program)
                + "</b> calls are looked for, in this order: <b>source files</b> (compiled with the program), <b>object "
                + "libraries</b> (<tt>.jar</tt>, made with <tt>plic -c</tt>) and <b>folders</b> (searched for <tt>NAME.pli</tt> "
                + "or <tt>NAME.jar</tt>, and for <tt>%INCLUDE</tt> files). The program's own folder is searched last.<br>"
                + (baseDir != null ? "The list is saved next to the program, as <tt>" + esc(depsName(program)) + "</tt>."
                        : "The list is saved with the program when you save it.") + "</body></html>");
        intro.setBorder(BorderFactory.createEmptyBorder(0, 0, 8, 0));

        list.setCellRenderer(new Renderer());
        list.setSelectionMode(ListSelectionModel.MULTIPLE_INTERVAL_SELECTION);
        list.setVisibleRowCount(9);
        list.addListSelectionListener(e -> {
            if (!e.getValueIsAdjusting()) showSelected();
        });
        list.getInputMap().put(KeyStroke.getKeyStroke(KeyEvent.VK_DELETE, 0), "remove");
        list.getActionMap().put("remove", new AbstractAction() {
            public void actionPerformed(java.awt.event.ActionEvent e) { remove(); }
        });
        list.setTransferHandler(new TransferHandler() {
            @Override
            public boolean canImport(TransferSupport s) { return s.isDataFlavorSupported(DataFlavor.javaFileListFlavor); }

            @Override
            public boolean importData(TransferSupport s) {
                try {
                    @SuppressWarnings("unchecked")
                    List<File> files = (List<File>) s.getTransferable().getTransferData(DataFlavor.javaFileListFlavor);
                    for (File f : files) add(f);
                    return true;
                } catch (Exception e) {
                    return false;
                }
            }
        });
        list.setToolTipText("Drop source files, libraries or folders here");

        JPanel buttons = new JPanel(new GridLayout(0, 1, 0, 4));
        buttons.add(button("Add Source Files...", this::addSources));
        buttons.add(button("Add Library (.jar)...", this::addLibraries));
        buttons.add(button("Add Folder...", this::addFolder));
        buttons.add(new JLabel());
        buttons.add(button("Remove", this::remove));
        buttons.add(button("Move Up", () -> move(-1)));
        buttons.add(button("Move Down", () -> move(1)));
        buttons.add(new JLabel());
        buttons.add(button("Check", this::check));
        JPanel east = new JPanel(new BorderLayout());
        east.add(buttons, BorderLayout.NORTH);
        east.setBorder(BorderFactory.createEmptyBorder(0, 8, 0, 0));

        details.setEditable(false);
        details.setLineWrap(true);
        details.setWrapStyleWord(true);
        details.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 12));
        details.setBackground(Theme.c().consoleBg);
        details.setText("Select a dependency to see the external procedures it provides.\n"
                + "Check compiles the program and shows where each external procedure it calls was found.");

        JSplitPane split = new JSplitPane(JSplitPane.VERTICAL_SPLIT, new JScrollPane(list), new JScrollPane(details));
        split.setResizeWeight(0.55);
        split.setBorder(BorderFactory.createEmptyBorder());

        JPanel center = new JPanel(new BorderLayout());
        center.add(split, BorderLayout.CENTER);
        center.add(east, BorderLayout.EAST);

        JButton ok = button("OK", () -> {
            accepted = true;
            dispose();
        });
        JPanel south = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 0));
        south.setBorder(BorderFactory.createEmptyBorder(8, 0, 0, 0));
        south.add(ok);
        south.add(button("Cancel", this::dispose));
        getRootPane().setDefaultButton(ok);
        getRootPane().registerKeyboardAction(e -> dispose(), KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0),
                JComponent.WHEN_IN_FOCUSED_WINDOW);

        JPanel root = new JPanel(new BorderLayout());
        root.setBorder(BorderFactory.createEmptyBorder(10, 10, 10, 10));
        root.add(intro, BorderLayout.NORTH);
        root.add(center, BorderLayout.CENTER);
        root.add(south, BorderLayout.SOUTH);
        setContentPane(root);
        pack();
        setMinimumSize(new Dimension(640, 420));
        setLocationRelativeTo(owner);
    }

    /** the edited list, or null if the dialog was cancelled */
    List<Path> result() { return accepted ? current() : null; }

    private List<Path> current() {
        List<Path> out = new ArrayList<>();
        for (int i = 0; i < model.size(); i++) out.add(model.get(i));
        return out;
    }

    static String depsName(String program) {
        int dot = program.lastIndexOf('.');
        return (dot > 0 ? program.substring(0, dot) : program) + ".deps";
    }

    private static String esc(String s) { return s.replace("&", "&amp;").replace("<", "&lt;"); }

    private static JButton button(String text, Runnable r) {
        JButton b = new JButton(text);
        b.addActionListener(e -> r.run());
        return b;
    }

    private String shown(Path p) {
        return Deps.relative(baseDir, p);
    }

    private final class Renderer extends DefaultListCellRenderer {
        @Override
        public Component getListCellRendererComponent(JList<?> l, Object value, int index, boolean sel, boolean focus) {
            Path p = (Path) value;
            Deps.Kind k = Deps.kind(p);
            String tag;
            switch (k) {
                case SOURCE: tag = "source "; break;
                case LIBRARY: tag = "library"; break;
                case FOLDER: tag = "folder "; break;
                case MISSING: tag = "MISSING"; break;
                default: tag = "?      ";
            }
            super.getListCellRendererComponent(l, "<html><tt>" + tag.replace(" ", "&nbsp;") + "</tt>&nbsp;&nbsp;"
                    + esc(shown(p)) + (k == Deps.Kind.FOLDER ? "/" : "") + "</html>", index, sel, focus);
            if (!sel && (k == Deps.Kind.MISSING || k == Deps.Kind.OTHER)) setForeground(Theme.c().bad);
            setToolTipText(p.toString());
            setBorder(BorderFactory.createEmptyBorder(2, 4, 2, 4));
            return this;
        }
    }

    private void add(File f) {
        Path p = f.toPath().toAbsolutePath().normalize();
        if (!model.contains(p)) model.addElement(p);
        list.setSelectedValue(p, true);
    }

    private JFileChooser chooser() {
        JFileChooser fc = new JFileChooser(lastDir);
        fc.setMultiSelectionEnabled(true);
        return fc;
    }

    private void choose(JFileChooser fc) {
        if (fc.showOpenDialog(this) != JFileChooser.APPROVE_OPTION) return;
        File[] fs = fc.isMultiSelectionEnabled() ? fc.getSelectedFiles() : new File[] {fc.getSelectedFile()};
        if (fs.length == 0 && fc.getSelectedFile() != null) fs = new File[] {fc.getSelectedFile()};
        for (File f : fs) {
            add(f);
            lastDir = f.getParentFile();
        }
    }

    private void addSources() {
        JFileChooser fc = chooser();
        fc.setDialogTitle("Add source files with external procedures");
        fc.setFileFilter(new FileNameExtensionFilter("PL/I source (*.pli, *.pl1)", "pli", "pl1", "PLI"));
        choose(fc);
    }

    private void addLibraries() {
        JFileChooser fc = chooser();
        fc.setDialogTitle("Add object libraries (made with plic -c)");
        fc.setFileFilter(new FileNameExtensionFilter("PL/I object library (*.jar)", "jar"));
        choose(fc);
    }

    private void addFolder() {
        JFileChooser fc = chooser();
        fc.setDialogTitle("Add a folder to search for NAME.pli and NAME.jar");
        fc.setMultiSelectionEnabled(false);
        fc.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
        choose(fc);
    }

    private void remove() {
        int[] sel = list.getSelectedIndices();
        for (int i = sel.length - 1; i >= 0; i--) model.remove(sel[i]);
        if (model.size() > 0 && sel.length > 0) list.setSelectedIndex(Math.min(sel[0], model.size() - 1));
    }

    private void move(int d) {
        int i = list.getSelectedIndex();
        int j = i + d;
        if (i < 0 || j < 0 || j >= model.size()) return;
        Path p = model.remove(i);
        model.add(j, p);
        list.setSelectedIndex(j);
        list.ensureIndexIsVisible(j);
    }

    /** what the selected dependency provides, worked out off the event thread */
    private void showSelected() {
        Path p = list.getSelectedValue();
        if (p == null) return;
        details.setText(p + "\n\n" + "Reading...");
        new SwingWorker<String, Void>() {
            @Override
            protected String doInBackground() {
                Deps.Kind k = Deps.kind(p);
                if (k == Deps.Kind.MISSING) return "This file or folder does not exist. The program will not compile until it is "
                        + "removed or created.";
                if (k == Deps.Kind.OTHER) return "This is not a PL/I source file (.pli), an object library (.jar) or a folder.";
                try {
                    List<String> names = Deps.provides(p);
                    if (names.isEmpty()) return k == Deps.Kind.FOLDER ? "The folder has no .pli or .jar files yet."
                            : "It defines no external procedures.";
                    String what = k == Deps.Kind.FOLDER ? "Procedures it can supply (from NAME.pli or NAME.jar files):\n"
                            : "External procedures it defines:\n";
                    return what + "   " + String.join("\n   ", names);
                } catch (Exception e) {
                    return "Cannot read it: " + e.getMessage();
                }
            }

            @Override
            protected void done() {
                if (p != list.getSelectedValue()) return;
                try {
                    details.setText(p + "\n\n" + get());
                } catch (Exception e) {
                    details.setText(p + "\n\n" + e);
                }
                details.setCaretPosition(0);
            }
        }.execute();
    }

    private void check() {
        details.setText("Compiling the program with these dependencies...");
        new SwingWorker<String, Void>() {
            @Override
            protected String doInBackground() {
                try {
                    Map<String, String> ext = checker.get();
                    if (ext.isEmpty()) return "The program compiles. It calls no external procedures from other files.";
                    StringBuilder sb = new StringBuilder("The program compiles. Its external procedures come from:\n");
                    int w = 0;
                    for (String n : ext.keySet()) w = Math.max(w, n.length());
                    for (Map.Entry<String, String> e : ext.entrySet())
                        sb.append("   ").append(String.format("%-" + w + "s", e.getKey())).append("  ").append(e.getValue()).append('\n');
                    return sb.toString();
                } catch (IllegalStateException e) {
                    return "The program does not compile:\n\n" + e.getMessage();
                }
            }

            @Override
            protected void done() {
                try {
                    details.setText(get());
                } catch (Exception e) {
                    details.setText(e.toString());
                }
                details.setCaretPosition(0);
            }
        }.execute();
    }
}
