package pli.ide;

import javax.swing.*;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.event.HyperlinkEvent;
import java.awt.*;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Help ▸ Built-in Functions: every built-in function, subroutine and pseudovariable plic knows,
 * by category, with its arguments, what it does and an example (from builtins.txt). A search
 * box filters by name and description; Insert puts a call into the editor.
 */
final class BuiltinHelp extends JPanel {

    /** one built-in, from a line NAME|SIGNATURE|description|example of builtins.txt */
    static final class Entry {
        final String name, signature, description, example, category;

        Entry(String name, String signature, String description, String example, String category) {
            this.name = name;
            this.signature = signature;
            this.description = description;
            this.example = example;
            this.category = category;
        }

        @Override
        public String toString() { return name; }
    }

    private static List<Entry> entries;

    /** the built-ins of builtins.txt, in its order (by category) */
    static synchronized List<Entry> entries() {
        if (entries != null) return entries;
        List<Entry> l = new ArrayList<>();
        try (InputStream in = BuiltinHelp.class.getResourceAsStream("builtins.txt")) {
            if (in != null) {
                String cat = "Other";
                for (String line : new String(in.readAllBytes(), StandardCharsets.UTF_8).split("\n")) {
                    if (line.startsWith("## ")) {
                        cat = line.substring(3).trim();
                        continue;
                    }
                    if (line.isBlank() || line.startsWith("#")) continue;
                    String[] f = line.split("\\|", 4);
                    l.add(new Entry(f[0].trim(), f.length > 1 ? f[1].trim() : f[0].trim(), f.length > 2 ? f[2].trim() : "",
                            f.length > 3 ? f[3].trim() : "", cat));
                }
            }
        } catch (IOException e) {
            // an empty list
        }
        entries = l;
        return l;
    }

    static Entry find(String name) {
        if (name == null) return null;
        String n = name.toUpperCase(Locale.ROOT);
        for (Entry e : entries()) if (e.name.equals(n)) return e;
        return null;
    }

    private final JTextField search = new JTextField(18) {
        @Override
        protected void paintComponent(Graphics g) {
            super.paintComponent(g);
            if (!getText().isEmpty()) return;
            // the placeholder
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            g2.setColor(Theme.c().textDim);
            Insets in = getInsets();
            FontMetrics fm = g2.getFontMetrics(getFont());
            g2.drawString("Search names and descriptions", in.left + 2, in.top + (getHeight() - in.top - in.bottom - fm.getHeight()) / 2 + fm.getAscent());
            g2.dispose();
        }
    };
    private final JComboBox<String> category = new JComboBox<>();
    private final DefaultListModel<Object> model = new DefaultListModel<>();
    private final JList<Object> list = new JList<>(model);
    private final JEditorPane page = new JEditorPane("text/html", "");
    private final JLabel count = new JLabel(" ");
    private final JButton insert = new JButton("Insert");
    private final Consumer<String> inserter;
    private Entry shown;
    private JDialog dialog;

    /** inserter: puts text into the editor at the caret (null: no Insert button) */
    BuiltinHelp(Font mono, Consumer<String> inserter) {
        super(new BorderLayout());
        this.inserter = inserter;

        category.addItem("All categories");
        Map<String, Integer> cats = new LinkedHashMap<>();
        for (Entry e : entries()) cats.merge(e.category, 1, Integer::sum);
        for (Map.Entry<String, Integer> c : cats.entrySet()) category.addItem(c.getKey());
        category.setMaximumRowCount(24);
        category.addActionListener(e -> refill(null));

        search.putClientProperty("JTextField.placeholderText", "Search");
        search.setToolTipText("Filter by name or description");
        search.getDocument().addDocumentListener(new DocumentListener() {
            public void insertUpdate(DocumentEvent e) { refill(null); }
            public void removeUpdate(DocumentEvent e) { refill(null); }
            public void changedUpdate(DocumentEvent e) { refill(null); }
        });
        // from the search box: Down goes into the list, Enter shows (or inserts) the first match
        search.getInputMap().put(KeyStroke.getKeyStroke(KeyEvent.VK_DOWN, 0), "toList");
        search.getActionMap().put("toList", new AbstractAction() {
            public void actionPerformed(java.awt.event.ActionEvent e) {
                list.requestFocusInWindow();
                if (list.getSelectedIndex() < 0) selectNext(0, 1);
            }
        });
        search.addActionListener(e -> {
            if (list.getSelectedIndex() < 0) selectNext(0, 1);
            list.requestFocusInWindow();
        });

        list.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        list.setCellRenderer(new Renderer(mono));
        list.addListSelectionListener(e -> {
            if (e.getValueIsAdjusting()) return;
            Object v = list.getSelectedValue();
            if (v instanceof String) {
                // a category heading: step over it
                int i = list.getSelectedIndex();
                selectNext(i, shownIndex() > i ? -1 : 1);
                return;
            }
            if (v instanceof Entry) show((Entry) v);
        });
        list.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent e) {
                if (e.getClickCount() == 2 && list.getSelectedValue() instanceof Entry) doInsert();
            }
        });
        list.getInputMap().put(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0), "insert");
        list.getActionMap().put("insert", new AbstractAction() {
            public void actionPerformed(java.awt.event.ActionEvent e) { doInsert(); }
        });

        page.setEditable(false);
        page.putClientProperty(JEditorPane.HONOR_DISPLAY_PROPERTIES, Boolean.TRUE);
        page.addHyperlinkListener(e -> {
            if (e.getEventType() != HyperlinkEvent.EventType.ACTIVATED || e.getDescription() == null) return;
            String d = e.getDescription();
            if (d.startsWith("bif:")) select(d.substring(4));
            else if (d.startsWith("cat:")) {
                search.setText("");
                category.setSelectedItem(d.substring(4));
            }
        });

        insert.setEnabled(false);
        insert.setVisible(inserter != null);
        insert.setToolTipText("Put a call of this built-in into the editor at the caret (Enter, or double-click)");
        insert.addActionListener(e -> doInsert());
        JButton close = new JButton("Close");
        close.addActionListener(e -> close());

        JPanel top = new JPanel(new BorderLayout(6, 0));
        top.add(search, BorderLayout.CENTER);
        top.add(category, BorderLayout.EAST);
        JPanel left = new JPanel(new BorderLayout(0, 6));
        left.add(top, BorderLayout.NORTH);
        JScrollPane ls = new JScrollPane(list, ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED, ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
        ls.setPreferredSize(new Dimension(300, 480));
        left.add(ls, BorderLayout.CENTER);
        JScrollPane ps = new JScrollPane(page);
        ps.setPreferredSize(new Dimension(520, 480));
        JSplitPane split = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, left, ps);
        split.setResizeWeight(0.35);
        split.setBorder(null);
        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 0));
        buttons.add(insert);
        buttons.add(close);
        JPanel bottom = new JPanel(new BorderLayout());
        bottom.add(count, BorderLayout.WEST);
        bottom.add(buttons, BorderLayout.EAST);
        bottom.setBorder(BorderFactory.createEmptyBorder(6, 0, 0, 0));
        setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));
        add(split, BorderLayout.CENTER);
        add(bottom, BorderLayout.SOUTH);
        registerKeyboardAction(e -> close(), KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0), JComponent.WHEN_IN_FOCUSED_WINDOW);
        registerKeyboardAction(e -> {
            search.requestFocusInWindow();
            search.selectAll();
        }, KeyStroke.getKeyStroke("ctrl F"), JComponent.WHEN_IN_FOCUSED_WINDOW);
        refill(null);
        showOverview();
    }

    private void close() {
        if (dialog != null) dialog.setVisible(false);
    }

    /** go to the built-in named name, if it is one (else stay where it was) */
    void goTo(String name) {
        Entry e = find(name);
        if (e != null) select(e.name);
        else if (shown == null) showOverview();
        else show(shown); // the theme may have changed
    }

    /** the search box's text (for a test) */
    void search(String q) { search.setText(q); }

    /** show it in a window of its own over owner, at the built-in named name if it is one */
    void open(Frame owner, String name) {
        if (dialog == null) {
            dialog = new JDialog(owner, "Built-in Functions", false);
            dialog.setContentPane(this);
            dialog.pack();
            dialog.setLocationRelativeTo(owner);
        }
        goTo(name);
        dialog.setVisible(true);
        dialog.toFront();
        search.requestFocusInWindow();
        search.selectAll();
    }

    /** select the built-in named name, clearing the filters if they hide it */
    void select(String name) {
        Entry e = find(name);
        if (e == null) return;
        if (!model.contains(e)) {
            search.setText("");
            category.setSelectedIndex(0);
            refill(null);
        }
        list.setSelectedValue(e, true);
        show(e);
    }

    private int shownIndex() { return shown == null ? -1 : model.indexOf(shown); }

    private void selectNext(int from, int step) {
        for (int i = from; i >= 0 && i < model.size(); i += step) {
            if (model.get(i) instanceof Entry) {
                list.setSelectedIndex(i);
                list.ensureIndexIsVisible(i);
                return;
            }
        }
        if (step < 0) selectNext(from, 1);
    }

    /** the entries the search and the category let through, under their category headings */
    private void refill(String keep) {
        String q = search.getText().trim().toLowerCase(Locale.ROOT);
        String cat = category.getSelectedIndex() <= 0 ? null : (String) category.getSelectedItem();
        Object sel = list.getSelectedValue();
        model.clear();
        String last = null;
        int n = 0;
        List<Entry> exact = new ArrayList<>();
        for (Entry e : entries()) {
            if (cat != null && !e.category.equals(cat)) continue;
            if (!q.isEmpty() && !e.name.toLowerCase(Locale.ROOT).contains(q) && !e.description.toLowerCase(Locale.ROOT).contains(q)
                    && !e.signature.toLowerCase(Locale.ROOT).contains(q)) continue;
            if (!e.category.equals(last)) {
                model.addElement(e.category);
                last = e.category;
            }
            model.addElement(e);
            if (!q.isEmpty() && e.name.toLowerCase(Locale.ROOT).startsWith(q)) exact.add(e);
            n++;
        }
        count.setText(n + (n == 1 ? " built-in" : " built-ins") + (q.isEmpty() && cat == null ? "" : " shown"));
        if (sel instanceof Entry && model.contains(sel)) list.setSelectedValue(sel, true);
        else if (!exact.isEmpty()) list.setSelectedValue(exact.get(0), true);
        else if (n == 0) {
            shown = null;
            insert.setEnabled(false);
            page.setText(html("<p class='dim'>No built-in matches <b>" + esc(search.getText().trim()) + "</b>.</p>"));
        }
    }

    private void show(Entry e) {
        shown = e;
        insert.setEnabled(inserter != null);
        StringBuilder b = new StringBuilder();
        b.append("<div class='cat'><a href='cat:").append(esc(e.category)).append("'>").append(esc(e.category)).append("</a></div>");
        b.append("<h1>").append(esc(e.name)).append("</h1>");
        b.append("<div class='sig'>").append(esc(e.signature)).append("</div>");
        b.append("<p>").append(esc(e.description)).append(".</p>"); // as written: it may start with an argument's name
        if (!e.example.isEmpty()) b.append("<h2>Example</h2><div class='ex'>").append(esc(e.example)).append("</div>");
        String alias = aliasOf(e);
        if (alias != null) b.append("<p>Another name for <a href='bif:").append(alias).append("'>").append(alias).append("</a>.</p>");
        if (e.signature.contains("[")) b.append("<p class='dim'>Arguments in [ ] may be left out.</p>");
        if (e.signature.startsWith("CALL ")) b.append("<p class='dim'>A subroutine: use it in a CALL statement.</p>");
        b.append("<h2>Also in ").append(esc(e.category)).append("</h2><p class='also'>");
        boolean first = true;
        for (Entry o : entries()) {
            if (!o.category.equals(e.category) || o == e) continue;
            if (!first) b.append(" &nbsp; ");
            b.append("<a href='bif:").append(o.name).append("'>").append(o.name).append("</a>");
            first = false;
        }
        b.append("</p>");
        page.setText(html(b.toString()));
        page.setCaretPosition(0);
    }

    private void showOverview() {
        StringBuilder b = new StringBuilder("<h1>Built-in functions</h1><p>")
                .append(entries().size()).append(" built-in functions, subroutines and pseudovariables, by category. ")
                .append("Type in the search box to find one by name or by what it does. In the editor, Shift+F1 ")
                .append("with the caret on a name opens its page.</p><table>");
        Map<String, Integer> cats = new LinkedHashMap<>();
        for (Entry e : entries()) cats.merge(e.category, 1, Integer::sum);
        for (Map.Entry<String, Integer> c : cats.entrySet())
            b.append("<tr><td><a href='cat:").append(esc(c.getKey())).append("'>").append(esc(c.getKey()))
                    .append("</a></td><td class='dim'>").append(c.getValue()).append("</td></tr>");
        b.append("</table>");
        page.setText(html(b.toString()));
        page.setCaretPosition(0);
    }

    /** "the size of x in bytes (STORAGE)": STORAGE, if that is an entry */
    private static String aliasOf(Entry e) {
        String d = e.description;
        if (!d.endsWith(")")) return null;
        int k = d.lastIndexOf('(');
        String n = d.substring(k + 1, d.length() - 1);
        if (!n.matches("(as )?[A-Z][A-Z0-9]+")) return null;
        n = n.startsWith("as ") ? n.substring(3) : n;
        return find(n) != null && !n.equals(e.name) ? n : null;
    }

    private void doInsert() {
        if (inserter == null || shown == null) return;
        inserter.accept(callText(shown));
    }

    /** what Insert puts into the editor: NAME() for a function, CALL NAME(); for a subroutine ($0: the caret) */
    static String callText(Entry e) {
        String sig = e.signature;
        boolean noArgs = sig.endsWith("()") || !sig.contains("(");
        if (sig.startsWith("CALL ")) return "CALL " + e.name + "($0);";
        return noArgs ? e.name + "()$0" : e.name + "($0)";
    }

    private String html(String body) {
        Theme t = Theme.c();
        Font f = UIManager.getFont("Label.font");
        int size = f == null ? 13 : f.getSize();
        String mono = "monospace";
        return "<html><head><style>"
                + "body{font-family:sans-serif;font-size:" + size + "pt;color:" + hex(t.text) + ";background:" + hex(t.editorBg) + ";margin:10px}"
                + "h1{font-size:" + (size + 8) + "pt;margin:2px 0 6px 0;color:" + hex(t.builtin) + "}"
                + "h2{font-size:" + (size + 1) + "pt;margin:14px 0 4px 0}"
                + ".sig{font-family:" + mono + ";font-size:" + (size + 1) + "pt;margin:4px 0 8px 0}"
                + ".ex{font-family:" + mono + ";padding:6px;background:" + hex(t.panel) + ";border:1px solid " + hex(t.border) + "}"
                + ".cat a{color:" + hex(t.textDim) + "}"
                + ".dim{color:" + hex(t.textDim) + "}"
                + "a{color:" + hex(t.accent) + ";text-decoration:none}"
                + ".also{line-height:150%}"
                + "td{padding:2px 14px 2px 0}"
                + "</style></head><body>" + body + "</body></html>";
    }

    private static String hex(Color c) { return String.format("#%02x%02x%02x", c.getRed(), c.getGreen(), c.getBlue()); }

    static String esc(String s) { return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("'", "&#39;"); }

    /** entries in the list: the name and its description; category headings in small capitals */
    private static final class Renderer extends DefaultListCellRenderer {
        private final Font mono;

        Renderer(Font mono) { this.mono = mono; }

        @Override
        public Component getListCellRendererComponent(JList<?> l, Object v, int i, boolean sel, boolean focus) {
            Theme t = Theme.c();
            if (v instanceof String) {
                JLabel h = (JLabel) super.getListCellRendererComponent(l, v.toString().toUpperCase(Locale.ROOT), i, false, false);
                h.setFont(h.getFont().deriveFont(Font.BOLD, h.getFont().getSize2D() - 1));
                h.setForeground(t.textDim);
                h.setBorder(BorderFactory.createEmptyBorder(i == 0 ? 2 : 10, 4, 2, 4));
                return h;
            }
            Entry e = (Entry) v;
            JLabel c = (JLabel) super.getListCellRendererComponent(l, "<html><span style='font-family:" + mono.getFamily() + "'>"
                    + esc(e.name) + "</span>&nbsp; <font color='" + hex(sel ? t.selectionText : t.textDim) + "'>" + esc(shortly(e.description))
                    + "</font></html>", i, sel, focus);
            c.setBorder(BorderFactory.createEmptyBorder(1, 12, 1, 4));
            c.setToolTipText(e.signature);
            return c;
        }

        private static String shortly(String d) { return d.length() > 44 ? d.substring(0, 42) + "…" : d; }
    }
}
