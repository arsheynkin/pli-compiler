package pli.ide;

import javax.swing.*;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.text.*;
import java.awt.*;
import java.awt.event.KeyEvent;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Find and replace in the editor: a bar above it, with every match highlighted. */
final class FindBar extends JPanel {
    private final JTextComponent editor;
    private final JTextField find = new JTextField(22), replace = new JTextField(22);
    private final JToggleButton caseBtn = new JToggleButton("Aa"), wordBtn = new JToggleButton("W");
    private final JLabel count = new JLabel(" ");
    private final JPanel replaceRow;
    private final List<Object> marks = new ArrayList<>();
    private final List<int[]> matches = new ArrayList<>();
    private final Timer refresh = new Timer(120, e -> search(false));
    private final Runnable onClose;

    FindBar(JTextComponent editor, Runnable onClose) {
        super(new BorderLayout());
        this.editor = editor;
        this.onClose = onClose;
        refresh.setRepeats(false);
        JPanel rows = new JPanel(new GridLayout(0, 1, 0, 4));
        rows.setOpaque(false);
        JPanel findRow = row();
        findRow.add(new JLabel(Icons.get("search", null)));
        findRow.add(find);
        caseBtn.setToolTipText("Match case");
        wordBtn.setToolTipText("Whole words only");
        for (JToggleButton b : new JToggleButton[] {caseBtn, wordBtn}) {
            b.setFocusable(false);
            b.setMargin(new Insets(1, 4, 1, 4));
            b.addActionListener(e -> search(false));
            findRow.add(b);
        }
        findRow.add(flat(Icons.get("up", null), "Previous match (Shift+F3)", () -> step(-1)));
        findRow.add(flat(Icons.get("down", null), "Next match (F3, Enter)", () -> step(1)));
        count.setForeground(Theme.c().textDim);
        count.setPreferredSize(new Dimension(110, count.getPreferredSize().height));
        findRow.add(count);
        rows.add(findRow);
        replaceRow = row();
        replaceRow.add(Box.createHorizontalStrut(16));
        replaceRow.add(replace);
        JButton one = new JButton("Replace"), all = new JButton("Replace All");
        one.addActionListener(e -> replaceOne());
        all.addActionListener(e -> replaceAll());
        replaceRow.add(one);
        replaceRow.add(all);
        rows.add(replaceRow);
        add(rows, BorderLayout.CENTER);
        JPanel east = new JPanel(new FlowLayout(FlowLayout.RIGHT, 0, 0));
        east.setOpaque(false);
        east.add(flat(Icons.get("close", null), "Close (Esc)", this::close));
        add(east, BorderLayout.EAST);

        find.getDocument().addDocumentListener(listener(() -> refresh.restart()));
        find.addActionListener(e -> step(1));
        replace.addActionListener(e -> replaceOne());
        for (JComponent c : new JComponent[] {find, replace, this}) {
            c.getInputMap(JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT).put(KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0), "close");
            c.getActionMap().put("close", act(this::close));
        }
        find.getInputMap().put(KeyStroke.getKeyStroke("shift ENTER"), "prev");
        find.getActionMap().put("prev", act(() -> step(-1)));
        // the text changes, or the editor shows another document: search again
        DocumentListener dl = listener(() -> { if (isVisible()) refresh.restart(); });
        editor.getDocument().addDocumentListener(dl);
        editor.addPropertyChangeListener("document", e -> {
            if (e.getOldValue() instanceof Document) ((Document) e.getOldValue()).removeDocumentListener(dl);
            if (e.getNewValue() instanceof Document) ((Document) e.getNewValue()).addDocumentListener(dl);
            clearMarks();
            if (isVisible()) refresh.restart();
        });
        setVisible(false);
    }

    @Override
    public void updateUI() {
        super.updateUI();
        setBackground(Theme.c().header);
        setBorder(BorderFactory.createCompoundBorder(BorderFactory.createMatteBorder(0, 0, 1, 0, Theme.c().border),
                BorderFactory.createEmptyBorder(4, 8, 4, 8)));
        if (count != null) count.setForeground(Theme.c().textDim);
    }

    /** highlight the matches again (the editor's highlighter was replaced) */
    void refreshMarks() {
        marks.clear();
        if (isVisible()) search(false);
    }

    private static JPanel row() {
        JPanel p = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
        p.setOpaque(false);
        return p;
    }

    static JButton flat(Icon icon, String tip, Runnable r) {
        JButton b = new JButton(icon);
        b.setToolTipText(tip);
        b.setFocusable(false);
        b.setBorder(BorderFactory.createEmptyBorder(4, 4, 4, 4));
        b.setContentAreaFilled(false);
        b.setRolloverEnabled(true);
        b.addChangeListener(e -> {
            b.setContentAreaFilled(b.getModel().isRollover());
            b.setBackground(Theme.c().hover);
        });
        b.addActionListener(e -> r.run());
        return b;
    }

    private static Action act(Runnable r) {
        return new AbstractAction() {
            public void actionPerformed(java.awt.event.ActionEvent e) { r.run(); }
        };
    }

    private static DocumentListener listener(Runnable r) {
        return new DocumentListener() {
            public void insertUpdate(DocumentEvent e) { r.run(); }
            public void removeUpdate(DocumentEvent e) { r.run(); }
            public void changedUpdate(DocumentEvent e) {}
        };
    }

    /** show the bar (with replace if asked), starting from the selected text */
    void open(boolean withReplace) {
        replaceRow.setVisible(withReplace);
        setVisible(true);
        String sel = editor.getSelectedText();
        if (sel != null && !sel.isEmpty() && !sel.contains("\n")) find.setText(sel);
        (withReplace && !find.getText().isEmpty() ? replace : find).requestFocusInWindow();
        find.selectAll();
        search(false);
        revalidate();
    }

    void close() {
        refresh.stop();
        setVisible(false);
        clearMarks();
        onClose.run();
    }

    /** F3 / Shift+F3 with the bar closed: the last search */
    void next(int dir) {
        if (find.getText().isEmpty()) {
            open(false);
            return;
        }
        if (!isVisible()) {
            open(false);
            return;
        }
        search(false);
        step(dir);
    }

    private void clearMarks() {
        Highlighter h = editor.getHighlighter();
        for (Object m : marks) h.removeHighlight(m);
        marks.clear();
    }

    private void search(boolean ignored) {
        clearMarks();
        matches.clear();
        if (!isVisible()) return;
        String needle = find.getText();
        if (needle.isEmpty()) {
            count.setText(" ");
            find.setForeground(Theme.c().text);
            return;
        }
        String text;
        try {
            text = editor.getDocument().getText(0, editor.getDocument().getLength());
        } catch (BadLocationException e) {
            return;
        }
        boolean cs = caseBtn.isSelected();
        String hay = cs ? text : text.toUpperCase(Locale.ROOT), n = cs ? needle : needle.toUpperCase(Locale.ROOT);
        for (int i = hay.indexOf(n); i >= 0 && matches.size() < 10_000; i = hay.indexOf(n, i + Math.max(1, n.length()))) {
            if (wordBtn.isSelected() && (i > 0 && word(text.charAt(i - 1)) || i + n.length() < text.length() && word(text.charAt(i + n.length()))))
                continue;
            matches.add(new int[] {i, i + n.length()});
        }
        Highlighter.HighlightPainter p = new DefaultHighlighter.DefaultHighlightPainter(Theme.c().match);
        for (int[] m : matches) {
            try {
                marks.add(editor.getHighlighter().addHighlight(m[0], m[1], p));
            } catch (BadLocationException ignore) {
                // gone
            }
        }
        find.setForeground(matches.isEmpty() ? Theme.c().bad : Theme.c().text);
        updateCount();
    }

    private static boolean word(char c) { return Character.isLetterOrDigit(c) || c == '_' || c == '#' || c == '@' || c == '$'; }

    private int currentIndex() {
        int s = editor.getSelectionStart(), e = editor.getSelectionEnd();
        for (int i = 0; i < matches.size(); i++) if (matches.get(i)[0] == s && matches.get(i)[1] == e) return i;
        return -1;
    }

    private void updateCount() {
        int k = currentIndex();
        count.setText(matches.isEmpty() ? "No results" : (k >= 0 ? (k + 1) + " of " : "") + matches.size() + (k >= 0 ? "" : " found"));
    }

    private void step(int dir) {
        if (matches.isEmpty()) {
            search(false);
            if (matches.isEmpty()) return;
        }
        int pos = dir > 0 ? editor.getSelectionEnd() : editor.getSelectionStart();
        int[] pick = null;
        if (dir > 0) {
            for (int[] m : matches) if (m[0] >= pos) { pick = m; break; }
            if (pick == null) pick = matches.get(0);
        } else {
            for (int i = matches.size() - 1; i >= 0; i--) if (matches.get(i)[1] <= pos) { pick = matches.get(i); break; }
            if (pick == null) pick = matches.get(matches.size() - 1);
        }
        editor.select(pick[0], pick[1]);
        try {
            Rectangle r = editor.modelToView2D(pick[0]).getBounds();
            r.grow(0, 60);
            editor.scrollRectToVisible(r);
        } catch (BadLocationException | NullPointerException ignored) {
            // not shown yet
        }
        editor.getCaret().setSelectionVisible(true);
        updateCount();
    }

    private void replaceOne() {
        if (!editor.isEditable()) return;
        if (currentIndex() < 0) {
            step(1);
            return;
        }
        editor.replaceSelection(replace.getText());
        search(false);
        step(1);
    }

    private void replaceAll() {
        if (!editor.isEditable()) return;
        search(false);
        if (matches.isEmpty()) return;
        int n = matches.size();
        Document d = editor.getDocument();
        try {
            for (int i = matches.size() - 1; i >= 0; i--) {
                int[] m = matches.get(i);
                d.remove(m[0], m[1] - m[0]);
                d.insertString(m[0], replace.getText(), null);
            }
        } catch (BadLocationException ignored) {
            // stop
        }
        search(false);
        count.setText(n + " replaced");
    }
}
