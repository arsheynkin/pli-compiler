package pli.ide;

import javax.swing.*;
import javax.swing.event.TreeExpansionEvent;
import javax.swing.event.TreeWillExpandListener;
import javax.swing.tree.*;
import java.awt.*;
import java.awt.datatransfer.StringSelection;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.*;
import java.util.List;
import java.util.function.Consumer;

/**
 * The debugger's panel: run controls, the call stack of PL/I procedures, and the variables of the
 * selected frame (values that changed since the last stop are shown in red).
 */
final class DebugView extends JPanel {
    interface Host {
        void cont();
        void stepOver();
        void stepInto();
        void stepOut();
        void pause();
        void stop();
        void close();
        /** a frame was selected: show its line, and its variables */
        void frameSelected(Debugger.Frame f);
        /** load an array's elements */
        void loadElements(Debugger.Var array, Consumer<List<Debugger.Var>> done);
        /** evaluate watch expressions in the selected frame (done is not called when the program is running) */
        void evaluate(List<String> exprs, Consumer<List<WatchEval.Result>> done);
        /** the list of watch expressions changed (to remember it) */
        void watchesChanged(List<String> exprs);
        /** target = value in the selected frame (method: whose variable, or null); done gets null or the error */
        void assign(String target, String method, String value, Consumer<String> done);
        /** choose the conditions that stop the program (condition breakpoints) */
        void conditionBreakpoints();
    }

    /** a watch expression and what it showed */
    private static final class Watch {
        String expr;
        String value = "", type = "";
        boolean error, changed, stale;
        /** the value at the previous stop */
        String previous;

        Watch(String expr) { this.expr = expr; }
    }

    private final List<Watch> watches = new ArrayList<>();
    private final WatchModel watchModel = new WatchModel();
    private final JTable watchTable = new JTable(watchModel);
    private final JTextField watchInput = new JTextField();

    private final Host host;
    private final JLabel state = new JLabel("Not debugging") {
        @Override
        public void setText(String t) {
            super.setText(t);
            // long reasons are cut off: the tooltip has all of it
            setToolTipText(t);
        }
    };
    private final DefaultListModel<Debugger.Frame> frames = new DefaultListModel<>();
    private final JList<Debugger.Frame> stack = new JList<>(frames);
    private final DefaultMutableTreeNode top = new DefaultMutableTreeNode();
    private final DefaultTreeModel model = new DefaultTreeModel(top);
    private final JTree vars = new JTree(model);
    final JButton contBtn, overBtn, intoBtn, outBtn, pauseBtn, stopBtn;
    /** values at the previous stop, by key: what changed is shown in red */
    private Map<String, String> previous = new HashMap<>();
    private final Map<String, String> current = new HashMap<>();
    private boolean selecting;

    DebugView(Host host) {
        super(new BorderLayout());
        this.host = host;
        JToolBar tb = new JToolBar();
        tb.setFloatable(false);
        tb.setBorder(BorderFactory.createEmptyBorder(1, 4, 1, 4));
        contBtn = button(tb, "run", new Color(0x2DA44E), "Continue running (F8)", host::cont);
        overBtn = button(tb, "stepOver", null, "Step Over: run the next statement, calls and all (F10)", host::stepOver);
        intoBtn = button(tb, "stepInto", null, "Step Into: run the next statement, stopping inside a procedure it calls (F11)", host::stepInto);
        outBtn = button(tb, "stepOut", null, "Step Out: run until the current procedure returns (Shift+F11)", host::stepOut);
        tb.addSeparator();
        pauseBtn = button(tb, "pause", null, "Pause: stop at the next statement", host::pause);
        stopBtn = button(tb, "stop", new Color(0xE5484D), "Stop: end the program (Shift+F5)", host::stop);
        tb.add(Box.createHorizontalGlue());
        button(tb, "close", null, "Close the debugger panel", host::close);

        state.setBorder(BorderFactory.createEmptyBorder(3, 8, 3, 8));
        state.setFont(state.getFont().deriveFont(Font.BOLD));
        JPanel head = new JPanel(new BorderLayout());
        head.add(tb, BorderLayout.NORTH);
        JButton conds = new JButton("Conditions...");
        conds.setToolTipText("Choose the PL/I conditions that stop the program when they are raised (ZERODIVIDE, ENDFILE, ...)");
        conds.setMargin(new Insets(0, 4, 0, 4));
        conds.setFocusable(false);
        conds.setFont(conds.getFont().deriveFont(conds.getFont().getSize2D() - 1f));
        conds.addActionListener(e -> host.conditionBreakpoints());
        head.add(state, BorderLayout.SOUTH);

        stack.setCellRenderer(new DefaultListCellRenderer() {
            @Override
            public Component getListCellRendererComponent(JList<?> l, Object v, int i, boolean sel, boolean f) {
                Debugger.Frame fr = (Debugger.Frame) v;
                super.getListCellRendererComponent(l, "<html><b>" + esc(fr.proc) + "</b>&nbsp;&nbsp;<font color='#777777'>"
                        + esc(fr.file) + ":" + fr.line + "</font></html>", i, sel, f);
                setBorder(BorderFactory.createEmptyBorder(1, 6, 1, 6));
                if (sel) {
                    setBackground(Theme.c().selection);
                    setForeground(Theme.c().selectionText);
                }
                return this;
            }
        });
        stack.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        stack.addListSelectionListener(e -> {
            if (e.getValueIsAdjusting() || selecting) return;
            Debugger.Frame f = stack.getSelectedValue();
            if (f != null) host.frameSelected(f);
        });

        vars.setRootVisible(false);
        vars.setShowsRootHandles(true);
        vars.setRowHeight(0);
        vars.setCellRenderer(new Renderer());
        ToolTipManager.sharedInstance().registerComponent(vars);
        vars.setToggleClickCount(0);
        vars.getInputMap().put(KeyStroke.getKeyStroke("F2"), "setValue");
        vars.getActionMap().put("setValue", new AbstractAction() {
            public void actionPerformed(java.awt.event.ActionEvent e) {
                TreePath p = vars.getSelectionPath();
                Debugger.Var v = p == null ? null : varOf(p);
                if (v != null && settable(v)) setVariable(v);
            }
        });
        vars.addTreeWillExpandListener(new TreeWillExpandListener() {
            public void treeWillExpand(TreeExpansionEvent e) { expanding((DefaultMutableTreeNode) e.getPath().getLastPathComponent()); }
            public void treeWillCollapse(TreeExpansionEvent e) {}
        });
        vars.addMouseListener(new MouseAdapter() {
            @Override
            public void mousePressed(MouseEvent e) {
                popup(e);
                if (e.getClickCount() == 2 && SwingUtilities.isLeftMouseButton(e)) {
                    TreePath p = vars.getPathForLocation(e.getX(), e.getY());
                    Debugger.Var v = p == null ? null : varOf(p);
                    if (v != null && settable(v)) {
                        e.consume();
                        setVariable(v);
                    }
                }
            }

            @Override
            public void mouseReleased(MouseEvent e) { popup(e); }
        });

        JPanel stackPanel = titled("Call Stack", new JScrollPane(stack));
        // the condition breakpoints are chosen from the call stack's heading
        JLabel stackTitle = (JLabel) ((BorderLayout) stackPanel.getLayout()).getLayoutComponent(BorderLayout.NORTH);
        JPanel stackHead = new JPanel(new BorderLayout());
        stackPanel.remove(stackTitle);
        stackHead.add(stackTitle, BorderLayout.CENTER);
        JPanel cp = new JPanel(new FlowLayout(FlowLayout.RIGHT, 4, 1));
        cp.add(conds);
        stackHead.add(cp, BorderLayout.EAST);
        stackPanel.add(stackHead, BorderLayout.NORTH);
        JPanel varPanel = titled("Variables", new JScrollPane(vars));
        JPanel watchPanel = titled("Watch", watchPane());
        JSplitPane lower = new JSplitPane(JSplitPane.VERTICAL_SPLIT, varPanel, watchPanel);
        lower.setResizeWeight(0.6);
        lower.setDividerSize(5);
        lower.setBorder(BorderFactory.createEmptyBorder());
        JSplitPane split = new JSplitPane(JSplitPane.VERTICAL_SPLIT, stackPanel, lower);
        split.setResizeWeight(0.2);
        split.setDividerSize(5);
        split.setBorder(BorderFactory.createEmptyBorder());
        add(head, BorderLayout.NORTH);
        add(split, BorderLayout.CENTER);
        setRunning(false, false);
    }

    private static JPanel titled(String t, JComponent c) {
        JPanel p = new JPanel(new BorderLayout());
        JLabel l = new JLabel("  " + t);
        l.setFont(l.getFont().deriveFont(Font.BOLD, l.getFont().getSize() - 1f));
        l.setForeground(Theme.c().textDim);
        l.setBorder(BorderFactory.createEmptyBorder(2, 0, 2, 0));
        p.add(l, BorderLayout.NORTH);
        c.setBorder(BorderFactory.createMatteBorder(1, 0, 0, 0, Theme.c().border));
        p.add(c, BorderLayout.CENTER);
        return p;
    }

    private static JButton button(JToolBar tb, String icon, Color color, String tip, Runnable r) {
        JButton b = FindBar.flat(Icons.get(icon, color), tip, r);
        b.setBorder(BorderFactory.createEmptyBorder(5, 6, 5, 6));
        tb.add(b);
        return b;
    }

    static String esc(String s) { return s == null ? "" : s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;"); }

    // ================================================================ states

    /** debugging: running (paused false) or stopped at a statement (paused true); not debugging: both false */
    /** stopped at a statement: values can be set */
    private boolean paused;

    void setRunning(boolean debugging, boolean paused) {
        this.paused = paused;
        contBtn.setEnabled(paused);
        overBtn.setEnabled(paused);
        intoBtn.setEnabled(paused);
        outBtn.setEnabled(paused);
        pauseBtn.setEnabled(debugging && !paused);
        stopBtn.setEnabled(debugging);
        vars.setEnabled(!debugging || paused);
        stack.setEnabled(!debugging || paused);
        if (!debugging) state.setText(frames.isEmpty() ? "Not debugging" : "The program has ended");
        else if (!paused) state.setText("Running…");
    }

    void paused(List<Debugger.Frame> fs, String reason) {
        selecting = true;
        frames.clear();
        for (Debugger.Frame f : fs) frames.addElement(f);
        selecting = false;
        Debugger.Frame f = fs.get(0);
        state.setText("<html>" + esc(reason) + " — <b>" + esc(f.proc) + "</b>, line " + f.line
                + (fs.size() > 1 ? "" : "") + "</html>");
        state.setForeground(reason.startsWith("Unhandled") ? Theme.c().bad : Theme.c().good);
        setRunning(true, true);
        stack.setSelectedIndex(0);
    }

    void resumed() {
        setRunning(true, false);
        state.setForeground(Theme.c().textDim);
        // what is shown now becomes the base for the next stop's changes
        previous = new HashMap<>(current);
        for (Watch w : watches) {
            w.previous = w.error ? null : w.value;
            w.stale = true;
        }
        watchModel.fireTableDataChanged();
    }

    void ended() {
        setRunning(false, false);
        state.setForeground(Theme.c().textDim);
    }

    void reset() {
        for (Watch w : watches) {
            w.value = "";
            w.type = "";
            w.previous = null;
            w.error = w.changed = w.stale = false;
        }
        watchModel.fireTableDataChanged();
        frames.clear();
        top.removeAllChildren();
        model.reload();
        previous = new HashMap<>();
        current.clear();
        state.setText("Starting…");
    }

    Debugger.Frame selectedFrame() { return stack.getSelectedValue(); }

    // ================================================================ variables

    /** show the variables of the selected frame, keeping what was expanded */
    void showVariables(List<Debugger.Var> list) {
        Set<String> open = expandedKeys();
        top.removeAllChildren();
        for (Debugger.Var v : list) top.add(node(v));
        model.reload();
        restore(top, open);
    }

    /** the top-level variables shown, by name (for showing a value when the mouse is over a name) */
    Map<String, Debugger.Var> topLevel() {
        Map<String, Debugger.Var> m = new LinkedHashMap<>();
        for (int i = 0; i < top.getChildCount(); i++) {
            Debugger.Var v = (Debugger.Var) ((DefaultMutableTreeNode) top.getChildAt(i)).getUserObject();
            if (!v.key.startsWith("@")) {
                m.putIfAbsent(v.name.toUpperCase(Locale.ROOT), v);
                continue;
            }
            for (Debugger.Var c : v.children) m.putIfAbsent(c.name.toUpperCase(Locale.ROOT), c); // an enclosing procedure's
        }
        return m;
    }

    private DefaultMutableTreeNode node(Debugger.Var v) {
        current.put(v.key, v.value);
        DefaultMutableTreeNode n = new DefaultMutableTreeNode(v);
        for (Debugger.Var c : v.children) n.add(node(c));
        if (v.isArray() && v.children.isEmpty()) n.add(new DefaultMutableTreeNode("loading…"));
        return n;
    }

    private void expanding(DefaultMutableTreeNode n) {
        if (!(n.getUserObject() instanceof Debugger.Var)) return;
        Debugger.Var v = (Debugger.Var) n.getUserObject();
        if (!v.isArray() || !v.children.isEmpty()) return;
        host.loadElements(v, elems -> {
            if (n.getParent() == null && n != top) return; // replaced meanwhile
            v.children.addAll(elems);
            n.removeAllChildren();
            for (Debugger.Var c : elems) n.add(node(c));
            model.nodeStructureChanged(n);
            vars.expandPath(new TreePath(n.getPath()));
        });
    }

    private Set<String> expandedKeys() {
        Set<String> s = new HashSet<>();
        Enumeration<TreePath> e = vars.getExpandedDescendants(new TreePath(top));
        if (e != null) while (e.hasMoreElements()) {
            Object o = ((DefaultMutableTreeNode) e.nextElement().getLastPathComponent()).getUserObject();
            if (o instanceof Debugger.Var) s.add(((Debugger.Var) o).key);
        }
        return s;
    }

    private void restore(DefaultMutableTreeNode n, Set<String> open) {
        for (int i = 0; i < n.getChildCount(); i++) {
            DefaultMutableTreeNode c = (DefaultMutableTreeNode) n.getChildAt(i);
            Object o = c.getUserObject();
            if (o instanceof Debugger.Var && open.contains(((Debugger.Var) o).key)) {
                vars.expandPath(new TreePath(c.getPath()));
                restore(c, open);
            }
        }
    }

    // ================================================================ watches

    private JComponent watchPane() {
        watchTable.setFillsViewportHeight(true);
        watchTable.setRowHeight(Math.max(watchTable.getRowHeight(), 20));
        watchTable.setShowGrid(false);
        watchTable.setIntercellSpacing(new Dimension(0, 0));
        watchTable.getTableHeader().setReorderingAllowed(false);
        watchTable.setSelectionMode(ListSelectionModel.MULTIPLE_INTERVAL_SELECTION);
        watchTable.getColumnModel().getColumn(0).setPreferredWidth(140);
        watchTable.getColumnModel().getColumn(1).setPreferredWidth(220);
        watchTable.setDefaultRenderer(Object.class, new WatchRenderer());
        watchTable.putClientProperty("terminateEditOnFocusLost", Boolean.TRUE);
        watchTable.getInputMap().put(KeyStroke.getKeyStroke("DELETE"), "removeWatch");
        watchTable.getActionMap().put("removeWatch", new AbstractAction() {
            public void actionPerformed(java.awt.event.ActionEvent e) { removeSelected(); }
        });
        watchTable.addMouseListener(new MouseAdapter() {
            @Override
            public void mousePressed(MouseEvent e) { watchPopup(e); }

            @Override
            public void mouseReleased(MouseEvent e) { watchPopup(e); }
        });
        watchInput.setToolTipText("<html>An expression to watch, evaluated at each stop in the selected frame:<br>"
                + "a name (<tt>N</tt>, <tt>PT.X</tt>, <tt>A(I+1)</tt>), arithmetic, comparisons, <tt>||</tt>, "
                + "and LENGTH, SUBSTR, INDEX, SUM, HBOUND, MOD, MAX, ...</html>");
        watchInput.putClientProperty("JTextField.placeholderText", "Add a watch: e.g. A(I) * 2");
        watchInput.addActionListener(e -> {
            String t = watchInput.getText().trim();
            if (t.isEmpty()) return;
            addWatch(t);
            watchInput.setText("");
        });
        JPanel p = new JPanel(new BorderLayout());
        p.add(new JScrollPane(watchTable), BorderLayout.CENTER);
        JPanel in = new JPanel(new BorderLayout(4, 0));
        in.setBorder(BorderFactory.createEmptyBorder(2, 4, 2, 4));
        JLabel l = new JLabel("Add:");
        in.add(l, BorderLayout.WEST);
        in.add(watchInput, BorderLayout.CENTER);
        p.add(in, BorderLayout.SOUTH);
        return p;
    }

    /** the watch expression for a node of the variables view */
    private static String watchExpr(Debugger.Var v) {
        if (v.key.startsWith("@") || v.key.endsWith("…")) return null;
        int k = v.key.indexOf(':');
        return k < 0 ? null : v.key.substring(k + 1);
    }

    void setWatches(List<String> exprs) {
        watches.clear();
        for (String e : exprs) if (!e.isBlank()) watches.add(new Watch(e));
        watchModel.fireTableDataChanged();
    }

    void addWatch(String expr) {
        watches.add(new Watch(expr));
        watchModel.fireTableDataChanged();
        int r = watches.size() - 1;
        watchTable.setRowSelectionInterval(r, r);
        watchTable.scrollRectToVisible(watchTable.getCellRect(r, 0, true));
        changed();
    }

    private void removeSelected() {
        if (watchTable.isEditing()) return;
        int[] rows = watchTable.getSelectedRows();
        for (int i = rows.length - 1; i >= 0; i--) if (rows[i] < watches.size()) watches.remove(rows[i]);
        watchModel.fireTableDataChanged();
        changed();
    }

    private void changed() {
        List<String> l = new ArrayList<>();
        for (Watch w : watches) l.add(w.expr);
        host.watchesChanged(l);
        refreshWatches();
    }

    /** evaluate the watches again (after a stop, or when the selected frame or the list changes) */
    void refreshWatches() {
        if (watches.isEmpty()) return;
        List<Watch> now = new ArrayList<>(watches);
        List<String> exprs = new ArrayList<>();
        for (Watch w : now) exprs.add(w.expr);
        host.evaluate(exprs, results -> {
            for (int i = 0; i < now.size() && i < results.size(); i++) {
                Watch w = now.get(i);
                WatchEval.Result r = results.get(i);
                w.value = r.value;
                w.type = r.type;
                w.error = r.error;
                w.stale = false;
                w.changed = !r.error && w.previous != null && !w.previous.equals(r.value);
            }
            watchModel.fireTableDataChanged();
        });
    }

    private void watchPopup(MouseEvent e) {
        if (!e.isPopupTrigger()) return;
        int row = watchTable.rowAtPoint(e.getPoint());
        if (row >= 0 && !watchTable.isRowSelected(row)) watchTable.setRowSelectionInterval(row, row);
        JPopupMenu m = new JPopupMenu();
        if (row >= 0 && row < watches.size()) {
            Watch w = watches.get(row);
            JMenuItem ed = new JMenuItem("Edit");
            ed.addActionListener(x -> watchTable.editCellAt(row, 0));
            JMenuItem cv = new JMenuItem("Copy Value");
            cv.addActionListener(x -> copy(w.value));
            JMenuItem rm = new JMenuItem("Remove");
            rm.addActionListener(x -> removeSelected());
            JMenuItem sv = new JMenuItem("Set Value...");
            sv.setEnabled(paused && !w.error);
            sv.addActionListener(x -> askValue(w.expr, null, w.value));
            m.add(sv);
            m.add(ed);
            m.add(cv);
            m.add(rm);
            m.addSeparator();
        }
        JMenuItem all = new JMenuItem("Remove All");
        all.setEnabled(!watches.isEmpty());
        all.addActionListener(x -> {
            watches.clear();
            watchModel.fireTableDataChanged();
            changed();
        });
        m.add(all);
        m.show(watchTable, e.getX(), e.getY());
    }

    private final class WatchModel extends javax.swing.table.AbstractTableModel {
        public int getRowCount() { return watches.size(); }

        public int getColumnCount() { return 2; }

        @Override
        public String getColumnName(int c) { return c == 0 ? "Expression" : "Value"; }

        public Object getValueAt(int r, int c) {
            Watch w = watches.get(r);
            return c == 0 ? w.expr : w.value;
        }

        @Override
        public boolean isCellEditable(int r, int c) { return c == 0 || paused && !watches.get(r).error && !watches.get(r).value.isEmpty(); }

        @Override
        public void setValueAt(Object v, int r, int c) {
            String t = String.valueOf(v).trim();
            if (c == 1) {
                Watch w = watches.get(r);
                if (!t.isEmpty() && !t.equals(w.value)) assign(w.expr, null, t, w.value);
                return;
            }
            if (t.isEmpty()) {
                watches.remove(r);
            } else {
                Watch w = watches.get(r);
                if (t.equals(w.expr)) return;
                w.expr = t;
                w.previous = null;
                w.value = "";
            }
            fireTableDataChanged();
            changed();
        }
    }

    private final class WatchRenderer extends javax.swing.table.DefaultTableCellRenderer {
        @Override
        public Component getTableCellRendererComponent(JTable t, Object value, boolean sel, boolean focus, int row, int col) {
            super.getTableCellRendererComponent(t, value, sel, false, row, col);
            Watch w = watches.get(row);
            setBorder(BorderFactory.createEmptyBorder(0, 6, 0, 6));
            setFont(t.getFont().deriveFont(col == 0 ? Font.BOLD : Font.PLAIN));
            setToolTipText(null);
            if (col == 1) {
                if (w.error) {
                    setFont(t.getFont().deriveFont(Font.ITALIC));
                    if (!sel) setForeground(Theme.c().bad);
                    setToolTipText(w.value);
                } else {
                    if (!sel) setForeground(w.stale ? Theme.c().stale : w.changed ? Theme.c().changed : Theme.c().text);
                    setToolTipText("<html>" + esc(w.value) + (w.type.isEmpty() ? "" : "<br><font color='#777777'>" + esc(w.type) + "</font>")
                            + (w.changed ? "<br>was " + esc(w.previous) : "") + "</html>");
                }
            } else if (!sel) {
                setForeground(Theme.c().text);
            }
            return this;
        }
    }

    private void popup(MouseEvent e) {
        if (!e.isPopupTrigger()) return;
        TreePath p = vars.getPathForLocation(e.getX(), e.getY());
        if (p == null) return;
        Object o = ((DefaultMutableTreeNode) p.getLastPathComponent()).getUserObject();
        if (!(o instanceof Debugger.Var)) return;
        Debugger.Var v = (Debugger.Var) o;
        vars.setSelectionPath(p);
        JPopupMenu m = new JPopupMenu();
        JMenuItem cv = new JMenuItem("Copy Value");
        cv.addActionListener(x -> copy(v.value));
        JMenuItem cn = new JMenuItem("Copy Name = Value");
        cn.addActionListener(x -> copy(v.name + " = " + v.value));
        String expr = watchExpr(v);
        if (settable(v)) {
            JMenuItem sv = new JMenuItem("Set Value...");
            sv.setAccelerator(KeyStroke.getKeyStroke("F2"));
            sv.setEnabled(paused);
            sv.addActionListener(x -> setVariable(v));
            m.add(sv);
        }
        if (expr != null) {
            JMenuItem aw = new JMenuItem("Add to Watch");
            aw.addActionListener(x -> addWatch(expr));
            m.add(aw);
            m.addSeparator();
        }
        m.add(cv);
        m.add(cn);
        m.show(vars, e.getX(), e.getY());
    }

    // ================================================================ setting values

    private static Debugger.Var varOf(TreePath p) {
        Object o = ((DefaultMutableTreeNode) p.getLastPathComponent()).getUserObject();
        return o instanceof Debugger.Var ? (Debugger.Var) o : null;
    }

    /** a scalar variable or an array element (not a structure, a whole array, a BASED variable...) */
    private static boolean settable(Debugger.Var v) {
        return watchExpr(v) != null && !v.isArray() && !v.type.equals("structure") && !v.type.equals("substructure")
                && !v.value.startsWith("(BASED") && !v.value.startsWith("(not allocated");
    }

    private void setVariable(Debugger.Var v) {
        int k = v.key.indexOf(':');
        askValue(watchExpr(v), v.key.substring(0, k), v.value);
    }

    /** ask for target's new value (an expression), and give it */
    private void askValue(String target, String method, String current) {
        if (!paused) return;
        JTextField f = new JTextField(current, 28);
        f.selectAll();
        JPanel p = new JPanel(new BorderLayout(0, 6));
        p.add(new JLabel("<html>New value of <b>" + esc(target) + "</b>: a constant or an expression<br>"
                + "<font color='#777777'>such as 42, 'text', '101'B, N + 1, A(I) * 2</font></html>"), BorderLayout.NORTH);
        p.add(f, BorderLayout.CENTER);
        JOptionPane pane = new JOptionPane(p, JOptionPane.PLAIN_MESSAGE, JOptionPane.OK_CANCEL_OPTION) {
            @Override
            public void selectInitialValue() { f.requestFocusInWindow(); }
        };
        f.addActionListener(e -> pane.setValue(JOptionPane.OK_OPTION));
        pane.createDialog(this, "Set Value").setVisible(true);
        if (!Integer.valueOf(JOptionPane.OK_OPTION).equals(pane.getValue()) || f.getText().isBlank()) return;
        assign(target, method, f.getText().trim(), current);
    }

    private void assign(String target, String method, String value, String retry) {
        host.assign(target, method, value, err -> {
            if (err != null) {
                JOptionPane.showMessageDialog(this, target + " = " + value + "\n\n" + err, "Cannot Set Value", JOptionPane.ERROR_MESSAGE);
                return;
            }
            state.setText("Set " + target + " = " + value);
            // show the new values everywhere: the variables, the watches and the editor's hover
            Debugger.Frame f = selectedFrame();
            if (f != null) host.frameSelected(f);
        });
    }

    private static void copy(String s) {
        Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(s), null);
    }

    private final class Renderer extends DefaultTreeCellRenderer {
        @Override
        public Component getTreeCellRendererComponent(JTree t, Object value, boolean sel, boolean exp, boolean leaf, int row,
                                                      boolean focus) {
            super.getTreeCellRendererComponent(t, value, sel, exp, leaf, row, focus);
            setIcon(null);
            Object o = ((DefaultMutableTreeNode) value).getUserObject();
            if (!(o instanceof Debugger.Var)) {
                setText("<html><i><font color='#888888'>" + esc(String.valueOf(o)) + "</font></i></html>");
                return this;
            }
            Debugger.Var v = (Debugger.Var) o;
            String prev = previous.get(v.key);
            boolean changed = prev != null && !prev.equals(v.value) && !v.value.isEmpty();
            boolean group = v.value.isEmpty() && !v.children.isEmpty();
            String val = v.value.length() > 160 ? v.value.substring(0, 160) + "…" : v.value;
            StringBuilder sb = new StringBuilder("<html>");
            if (v.key.startsWith("@")) {
                sb.append("<i><font color='#5C6BC0'>").append(esc(v.name)).append("</font></i>&nbsp;<font color='#999999'>")
                        .append(esc(v.type)).append("</font>");
            } else {
                sb.append("<b>").append(esc(v.name)).append("</b>");
                if (!group) {
                    sb.append(" = ");
                    if (changed && !sel) sb.append("<font color='#D32F2F'>");
                    sb.append(esc(val));
                    if (changed && !sel) sb.append("</font>");
                }
                if (!v.type.isEmpty()) sb.append("&nbsp;&nbsp;<font color='#999999'>").append(esc(v.type)).append("</font>");
            }
            setText(sb.append("</html>").toString());
            setToolTipText(v.type.isEmpty() ? v.value : v.name + ": " + v.type + (changed ? "   (was " + prev + ")" : ""));
            return this;
        }
    }
}
