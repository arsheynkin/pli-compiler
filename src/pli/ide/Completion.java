package pli.ide;

import javax.swing.*;
import javax.swing.event.CaretListener;
import javax.swing.text.BadLocationException;
import javax.swing.text.JTextComponent;
import java.awt.*;
import java.awt.event.KeyAdapter;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.geom.Rectangle2D;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.*;
import java.util.List;
import javax.swing.Timer;
import java.util.function.Supplier;

/**
 * Code completion for the PL/I editor: a list of the names that fit at the caret (the program's
 * variables, structure members, procedures and labels, external procedures, built-in functions,
 * keywords and statement templates), as you type or with Ctrl+Space; and the parameters of the
 * function being called.
 */
final class Completion {
    /** what the editor is editing */
    interface Source {
        List<Path> deps();
        File file();
    }

    /** one suggestion */
    static final class Item {
        final PliSymbols.Sym sym;
        /** what is inserted (a snippet: its template, with $0 where the caret goes) */
        String insert;
        int score;
        boolean inScope;

        Item(PliSymbols.Sym sym) {
            this.sym = sym;
            this.insert = sym.name;
        }
    }

    private final JTextComponent editor;
    private final Source source;
    private final DefaultListModel<Item> model = new DefaultListModel<>();
    private final JList<Item> list = new JList<>(model);
    private final JPanel popup = new JPanel(new BorderLayout());
    private final JScrollPane listScroll = new JScrollPane(list);
    private final JLabel docPane = new JLabel();
    private String docText = "";
    private final JLabel hint = new JLabel();
    private final Timer autoTimer;
    /** the word being completed starts here */
    private int wordStart = -1;
    /** after "X.": only members */
    private boolean memberMode;
    /** opened with Ctrl+Space (shows even with nothing typed) */
    private boolean manual;
    private boolean auto = true;
    private boolean inserting;
    private PliSymbols cache;
    private String cacheText;

    Completion(JTextComponent editor, Source source) {
        this.editor = editor;
        this.source = source;
        autoTimer = new Timer(140, e -> {
            if (editor.isEditable() && editor.hasFocus()) show(false);
        });
        autoTimer.setRepeats(false);
        list.setCellRenderer(new Renderer());
        list.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        list.setFocusable(false);
        list.setFixedCellHeight(22);
        list.addListSelectionListener(e -> updateDoc());
        list.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent e) {
                if (e.getClickCount() == 2) accept();
            }
        });
        listScroll.setFocusable(false);
        listScroll.setBorder(BorderFactory.createEmptyBorder());
        docPane.setOpaque(true);
        docPane.setVerticalAlignment(SwingConstants.TOP);
        popup.add(listScroll, BorderLayout.CENTER);
        popup.add(docPane, BorderLayout.SOUTH);
        popup.setVisible(false);
        hint.setVisible(false);
        hint.setOpaque(true);

        editor.addKeyListener(new KeyAdapter() {
            @Override
            public void keyPressed(KeyEvent e) {
                if (popup.isVisible()) {
                    switch (e.getKeyCode()) {
                        case KeyEvent.VK_UP: move(-1); e.consume(); return;
                        case KeyEvent.VK_DOWN: move(1); e.consume(); return;
                        case KeyEvent.VK_PAGE_UP: move(-8); e.consume(); return;
                        case KeyEvent.VK_PAGE_DOWN: move(8); e.consume(); return;
                        case KeyEvent.VK_ESCAPE: hide(); e.consume(); return;
                        case KeyEvent.VK_TAB:
                            if (e.getModifiersEx() == 0) {
                                accept();
                                e.consume();
                            }
                            return;
                        case KeyEvent.VK_ENTER:
                            if (e.getModifiersEx() == 0 && !typedInFull()) {
                                accept();
                                e.consume();
                            } else {
                                hide();
                            }
                            return;
                        default:
                            break;
                    }
                } else if (hint.isVisible() && e.getKeyCode() == KeyEvent.VK_ESCAPE) {
                    hint.setVisible(false);
                    e.consume();
                }
            }

            @Override
            public void keyTyped(KeyEvent e) {
                char c = e.getKeyChar();
                if (!editor.isEditable() || e.isControlDown() || e.isAltDown()) return;
                if (word(c)) {
                    if (!popup.isVisible() && auto) autoTimer.restart();
                } else if (c == '.') {
                    SwingUtilities.invokeLater(() -> {
                        int p = editor.getCaretPosition();
                        if (auto && p >= 2 && (word(charAt(p - 2)) || charAt(p - 2) == ')')) show(false);
                    });
                } else if (c == '(' || c == ',') {
                    hide();
                    SwingUtilities.invokeLater(Completion.this::updateHint);
                } else if (popup.isVisible() && c != KeyEvent.CHAR_UNDEFINED && c != '\b') {
                    hide();
                }
            }
        });
        CaretListener cl = e -> SwingUtilities.invokeLater(() -> {
            if (inserting) return;
            if (popup.isVisible()) refilter();
            if (hint.isVisible()) updateHint();
        });
        editor.addCaretListener(cl);
        editor.addFocusListener(new java.awt.event.FocusAdapter() {
            @Override
            public void focusLost(java.awt.event.FocusEvent e) {
                hide();
                hint.setVisible(false);
            }
        });
    }

    void setAuto(boolean on) { auto = on; }

    // ================================================================ showing

    /** Ctrl+Space */
    void complete() { show(true); }

    private void show(boolean byHand) {
        if (!editor.isEditable()) return;
        int caret = editor.getCaretPosition();
        PliSymbols s = symbols();
        if (!s.isCode(caret) || (caret > 0 && !s.isCode(caret - 1) && caret - 1 < s.text.length() && !Character.isWhitespace(s.text.charAt(caret - 1)))) {
            if (byHand) beep("no completion inside a string or a comment");
            return;
        }
        int ws = caret;
        while (ws > 0 && word(charAt(ws - 1))) ws--;
        String prefix = text(ws, caret);
        memberMode = ws > 0 && charAt(ws - 1) == '.';
        if (!byHand && !memberMode && (prefix.length() < 2 || !Character.isLetter(prefix.charAt(0)) || declaringName(s, ws))) return;
        wordStart = ws;
        manual = byHand;
        List<Item> items = items(s, prefix, ws);
        if (items.isEmpty()) {
            hide();
            if (byHand) beep("no suggestions");
            return;
        }
        // Ctrl+Space with one match: just insert it
        if (byHand && items.size() == 1 && !prefix.isEmpty()) {
            model.clear();
            model.addElement(items.get(0));
            list.setSelectedIndex(0);
            accept();
            return;
        }
        // as you type: nothing to add when the only match is what was typed
        if (!byHand && items.size() == 1 && items.get(0).sym.name.equalsIgnoreCase(prefix)) return;
        fill(items);
        place();
    }

    private void fill(List<Item> items) {
        model.clear();
        for (Item i : items) model.addElement(i);
        list.setSelectedIndex(0);
        list.ensureIndexIsVisible(0);
        updateDoc();
    }

    private void refilter() {
        int caret = editor.getCaretPosition();
        if (caret < wordStart || wordStart < 0) {
            hide();
            return;
        }
        for (int i = wordStart; i < caret; i++) {
            if (!word(charAt(i))) {
                hide();
                return;
            }
        }
        String prefix = text(wordStart, caret);
        if (prefix.isEmpty() && !manual && !memberMode) {
            hide();
            return;
        }
        List<Item> items = items(cache != null ? cache : symbols(), prefix, wordStart); // the scan from when the list opened
        if (items.isEmpty()) {
            hide();
            return;
        }
        fill(items);
        place();
    }

    void hide() {
        popup.setVisible(false);
        autoTimer.stop();
    }

    boolean isShowing() { return popup.isVisible(); }

    private void place() {
        JRootPane root = SwingUtilities.getRootPane(editor);
        if (root == null) return;
        JLayeredPane lp = root.getLayeredPane();
        if (popup.getParent() != lp) {
            lp.add(popup, JLayeredPane.POPUP_LAYER);
            lp.add(hint, JLayeredPane.POPUP_LAYER);
        }
        styleNow();
        Rectangle caret;
        try {
            Rectangle2D r = editor.modelToView2D(wordStart);
            if (r == null) return;
            caret = SwingUtilities.convertRectangle(editor, r.getBounds(), lp);
        } catch (BadLocationException e) {
            return;
        }
        FontMetrics fm = list.getFontMetrics(list.getFont());
        int w = 300;
        for (int i = 0; i < Math.min(model.size(), 60); i++) {
            Item it = model.get(i);
            w = Math.max(w, 56 + fm.stringWidth(label(it)) + fm.stringWidth(detail(it)));
        }
        w = Math.min(w, 620);
        int rows = Math.min(model.size(), 10);
        int listH = rows * list.getFixedCellHeight() + 2;
        // the width fixed in the HTML, so the label measures the wrapped height
        docPane.setText("<html><div style='width:" + (w - 26) + "px'>" + docText + "</div></html>");
        int docH = docPane.isVisible() ? Math.min(180, docPane.getPreferredSize().height) : 0;
        int h = listH + docH + 2;
        listScroll.setPreferredSize(new Dimension(w, listH));
        int x = Math.max(0, Math.min(caret.x - 30, lp.getWidth() - w - 4));
        int y = caret.y + caret.height + 2;
        if (y + h > lp.getHeight() && caret.y - h - 2 >= 0) y = caret.y - h - 2;
        popup.setBounds(x, y, w + 2, h);
        popup.revalidate();
        popup.setVisible(true);
        popup.repaint();
    }

    private void styleNow() {
        Theme t = Theme.c();
        popup.setBorder(BorderFactory.createLineBorder(t.border));
        list.setBackground(t.field);
        list.setForeground(t.text);
        list.setSelectionBackground(t.selection);
        list.setSelectionForeground(t.selectionText);
        list.setFont(editor.getFont().deriveFont(Math.max(12f, editor.getFont().getSize2D() - 1)));
        docPane.setBackground(t.header);
        docPane.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createMatteBorder(1, 0, 0, 0, t.border),
                BorderFactory.createEmptyBorder(5, 8, 6, 8)));
        docPane.setFont(Theme.uiFont(12));
        docPane.setForeground(t.text);
        hint.setBackground(t.tooltip);
        hint.setForeground(t.text);
        hint.setFont(editor.getFont().deriveFont(Math.max(12f, editor.getFont().getSize2D() - 1)));
        hint.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createLineBorder(t.border), BorderFactory.createEmptyBorder(3, 7, 3, 7)));
    }

    private void move(int d) {
        if (model.isEmpty()) return;
        int i = Math.max(0, Math.min(model.size() - 1, list.getSelectedIndex() + d));
        if (d == 1 && list.getSelectedIndex() == model.size() - 1) i = 0;
        if (d == -1 && list.getSelectedIndex() == 0) i = model.size() - 1;
        list.setSelectedIndex(i);
        list.ensureIndexIsVisible(i);
    }

    private void updateDoc() {
        Item it = list.getSelectedValue();
        if (it == null) {
            docPane.setVisible(false);
            return;
        }
        String html = docHtml(it);
        docPane.setVisible(html != null);
        if (html != null) docText = html;
        if (popup.isVisible()) place();
    }

    /** the word typed is the selected suggestion already: Enter is a new line */
    private boolean typedInFull() {
        Item it = list.getSelectedValue();
        if (it == null || it.sym.kind == PliSymbols.Kind.SNIPPET) return false;
        return text(wordStart, editor.getCaretPosition()).equalsIgnoreCase(it.sym.name);
    }

    private void beep(String why) {
        Toolkit.getDefaultToolkit().beep();
    }

    // ================================================================ accepting

    private void accept() {
        Item it = list.getSelectedValue();
        hide();
        if (it == null) return;
        int caret = editor.getCaretPosition();
        String typed = text(wordStart, caret);
        // the rest of the word after the caret is replaced too
        int end = caret;
        while (end < editor.getDocument().getLength() && word(charAt(end))) end++;
        inserting = true;
        try {
            editor.select(wordStart, end);
            PliSymbols.Kind k = it.sym.kind;
            if (k == PliSymbols.Kind.SNIPPET) {
                insertSnippet(it.insert, lowerCase(typed));
            } else {
                String name = k == PliSymbols.Kind.KEYWORD || k == PliSymbols.Kind.BUILTIN ? caseLike(it.sym.name, typed) : it.sym.name;
                boolean call = it.sym.signature != null && !it.sym.signature.endsWith("()") && charAt(end) != '(';
                boolean noArgs = it.sym.signature != null && it.sym.signature.endsWith("()");
                if (call) {
                    editor.replaceSelection(name + "()");
                    editor.setCaretPosition(editor.getCaretPosition() - 1);
                } else {
                    editor.replaceSelection(name + (noArgs && k != PliSymbols.Kind.BUILTIN ? "()" : ""));
                }
            }
        } finally {
            inserting = false;
        }
        cacheText = null;
        SwingUtilities.invokeLater(this::updateHint);
    }

    private void insertSnippet(String template, boolean lower) {
        String indent = "";
        try {
            int ls = javax.swing.text.Utilities.getRowStart(editor, wordStart);
            String before = text(ls, wordStart);
            int k = 0;
            while (k < before.length() && before.charAt(k) == ' ') k++;
            indent = before.substring(0, k);
        } catch (BadLocationException ignored) {
            // no indent
        }
        String t = lower ? template.toLowerCase(Locale.ROOT) : template;
        t = t.replace("\n", "\n" + indent);
        int at = t.indexOf("$0");
        t = t.replace("$0", "");
        int start = editor.getSelectionStart();
        editor.replaceSelection(t);
        if (at >= 0) editor.setCaretPosition(start + at);
    }

    private static boolean lowerCase(String typed) { return !typed.isEmpty() && typed.equals(typed.toLowerCase(Locale.ROOT)); }

    private static String caseLike(String name, String typed) { return lowerCase(typed) ? name.toLowerCase(Locale.ROOT) : name; }

    // ================================================================ signature help

    private void updateHint() {
        int caret = editor.getCaretPosition();
        PliSymbols s = symbols();
        // the innermost unclosed '(' before the caret on this statement, and the name before it
        int depth = 0, args = 0, open = -1;
        for (int i = caret - 1; i >= 0 && caret - i < 2000; i--) {
            if (!s.isCode(i)) continue;
            char c = s.text.charAt(i);
            if (c == ';') break;
            if (c == ')') depth++;
            else if (c == '(') {
                if (depth == 0) {
                    open = i;
                    break;
                }
                depth--;
            } else if (c == ',' && depth == 0) args++;
        }
        if (open < 0) {
            hint.setVisible(false);
            return;
        }
        int ne = open;
        while (ne > 0 && charAt(ne - 1) == ' ') ne--;
        int ns = ne;
        while (ns > 0 && word(charAt(ns - 1))) ns--;
        String name = text(ns, ne).toUpperCase(Locale.ROOT);
        PliSymbols.Sym f = name.isEmpty() ? null : callable(s, name);
        if (f == null || f.signature == null || f.signature.endsWith("()")) {
            hint.setVisible(false);
            return;
        }
        hint.setText("<html>" + highlightArg(f.signature, args) + "</html>");
        JRootPane root = SwingUtilities.getRootPane(editor);
        if (root == null) return;
        JLayeredPane lp = root.getLayeredPane();
        if (hint.getParent() != lp) {
            lp.add(popup, JLayeredPane.POPUP_LAYER);
            lp.add(hint, JLayeredPane.POPUP_LAYER);
        }
        styleNow();
        try {
            Rectangle2D r = editor.modelToView2D(ns);
            if (r == null) return;
            Rectangle c = SwingUtilities.convertRectangle(editor, r.getBounds(), lp);
            Dimension d = hint.getPreferredSize();
            int y = c.y - d.height - 3;
            if (y < 0) y = c.y + c.height + 3;
            hint.setBounds(Math.max(0, Math.min(c.x - 8, lp.getWidth() - d.width - 4)), y, d.width, d.height);
            hint.setVisible(true);
        } catch (BadLocationException ignored) {
            hint.setVisible(false);
        }
    }

    /** SUBSTR(s, <b>position</b>, [length]) for argument 1 */
    private static String highlightArg(String sig, int arg) {
        int open = sig.indexOf('(');
        int close = sig.lastIndexOf(')');
        if (open < 0 || close < open) return DebugView.esc(sig);
        String inner = sig.substring(open + 1, close);
        // optional parts: "s, position [, length]" -> pieces at top-level commas, brackets kept
        List<String> parts = new ArrayList<>();
        int depth = 0, start = 0;
        for (int i = 0; i < inner.length(); i++) {
            char c = inner.charAt(i);
            if (c == '(') depth++;
            else if (c == ')') depth--;
            else if (c == ',' && depth <= 0) {
                parts.add(inner.substring(start, i));
                start = i + 1;
            }
        }
        parts.add(inner.substring(start));
        // "[, length]" splits as "position [" and " length]": put the bracket with its argument
        List<String> fixed = new ArrayList<>();
        for (String p : parts) fixed.add(p);
        for (int i = 0; i + 1 < fixed.size(); i++) {
            if (fixed.get(i).trim().endsWith("[")) {
                String a = fixed.get(i).trim();
                fixed.set(i, a.substring(0, a.length() - 1).trim());
                fixed.set(i + 1, "[" + fixed.get(i + 1).trim());
            }
        }
        boolean variadic = sig.contains("...");
        StringBuilder sb = new StringBuilder("<b>").append(DebugView.esc(sig.substring(0, open))).append("</b>(");
        for (int i = 0; i < fixed.size(); i++) {
            if (i > 0) sb.append(", ");
            String p = DebugView.esc(fixed.get(i).trim());
            boolean cur = i == arg || variadic && i == fixed.size() - 1 && arg >= i;
            sb.append(cur ? "<u><b>" + p + "</b></u>" : p);
        }
        return sb.append(")").toString();
    }

    private PliSymbols.Sym callable(PliSymbols s, String name) {
        for (PliSymbols.Sym y : s.syms)
            if (y.name.equalsIgnoreCase(name) && (y.kind == PliSymbols.Kind.PROCEDURE || y.kind == PliSymbols.Kind.ENTRY || y.kind == PliSymbols.Kind.EXTERNAL)) return y;
        // a variable of that name hides the built-in (A(I) is a subscript)
        for (PliSymbols.Sym y : s.syms) if (y.name.equalsIgnoreCase(name)) return null;
        for (PliSymbols.Sym y : PliSymbols.externals(source.deps(), source.file())) if (y.name.equalsIgnoreCase(name)) return y;
        return BUILTINS.get(name);
    }

    // ================================================================ suggestions

    private PliSymbols symbols() {
        String t;
        try {
            t = editor.getDocument().getText(0, editor.getDocument().getLength());
        } catch (BadLocationException e) {
            t = "";
        }
        if (!t.equals(cacheText)) {
            cache = PliSymbols.scan(t);
            cacheText = t;
        }
        return cache;
    }

    /** where the caret is: what kind of name fits */
    private enum Context { STATEMENT, CALL, GOTO, DECLARE_ATTRIBUTES, EXPRESSION }

    private Context context(PliSymbols s, int ws) {
        // the statement so far, without labels and prefixes
        int i = ws - 1;
        while (i >= 0 && s.text.charAt(i) != ';') i--;
        String before = mask(s, i + 1, ws).replaceAll("^\\s*((\\([A-Za-z, ]*\\)|[A-Za-z_#@$][\\w#@$]*)\\s*:(?!=)\\s*)*", "");
        String up = before.toUpperCase(Locale.ROOT).trim();
        if (up.isEmpty() || up.matches(".*\\b(THEN|ELSE|OTHERWISE|OTHER)$") || up.matches("(.*\\s)?WHEN\\s*\\(.*\\)$")) return Context.STATEMENT;
        if (up.matches("CALL")) return Context.CALL;
        if (up.matches("GO\\s*TO")) return Context.GOTO;
        if (up.matches("(DCL|DECLARE)\\b.*")) return Context.DECLARE_ATTRIBUTES;
        return Context.EXPRESSION;
    }

    /** typing the name of a new variable in a DECLARE: no suggestions as you type */
    private boolean declaringName(PliSymbols s, int ws) {
        int i = ws - 1;
        while (i >= 0 && s.text.charAt(i) != ';') i--;
        String before = mask(s, i + 1, ws).trim().toUpperCase(Locale.ROOT);
        if (!before.matches("(?s)(.*:\\s*)?(DCL|DECLARE)\\b.*")) return false;
        // after DCL, a level number, '(' or a top-level ',': a name comes next
        String body = before.replaceFirst("(?s)^.*?\\b(DCL|DECLARE)\\b", "");
        int depth = 0;
        for (char c : body.toCharArray()) {
            if (c == '(') depth++;
            else if (c == ')') depth--;
        }
        String last = body.replaceAll("\\s+$", "");
        return last.isEmpty() || last.endsWith(",") && depth == 0 || last.matches("(?s).*(^|,)\\s*\\d+$") || last.endsWith("(") && depth == 1
                && last.matches("(?s).*(^|,)\\s*(\\d+\\s*)?\\($") || depth == 1 && last.matches("(?s).*(^|,)\\s*(\\d+\\s*)?\\([^)]*,$");
    }

    private static String mask(PliSymbols s, int from, int to) {
        StringBuilder b = new StringBuilder();
        for (int i = Math.max(0, from); i < to && i < s.text.length(); i++) b.append(s.isCode(i) ? s.text.charAt(i) : ' ');
        return b.toString();
    }

    private List<Item> items(PliSymbols s, String prefix, int ws) {
        String p = prefix.toUpperCase(Locale.ROOT);
        List<Item> out = new ArrayList<>();
        if (memberMode) {
            // PT.INNER. -> the members of PT.INNER
            List<String> chain = new ArrayList<>();
            int i = ws - 1; // the '.'
            while (i > 0 && charAt(i) == '.') {
                int e = i;
                if (e > 0 && charAt(e - 1) == ')') {
                    int depth = 0;
                    for (e = e - 1; e >= 0; e--) {
                        if (charAt(e) == ')') depth++;
                        else if (charAt(e) == '(' && --depth == 0) break;
                    }
                }
                int st = e;
                while (st > 0 && word(charAt(st - 1))) st--;
                if (st == e) break;
                chain.add(0, text(st, e));
                i = st - 1;
            }
            if (chain.isEmpty()) return out;
            String q = s.structureFor(chain);
            if (q == null) return out;
            for (PliSymbols.Sym m : s.membersOf(q)) {
                if (!m.name.toUpperCase(Locale.ROOT).startsWith(p)) continue;
                Item it = new Item(m);
                it.inScope = true;
                it.score = 1000 - m.line;
                out.add(it);
            }
            out.sort((a, b) -> Integer.compare(b.score, a.score));
            return out;
        }
        Context ctx = context(s, ws);
        List<String> scope = s.scopeAt(ws);
        Set<String> seen = new HashSet<>();
        List<PliSymbols.Sym> all = new ArrayList<>(s.syms);
        all.addAll(PliSymbols.externals(source.deps(), source.file()));
        for (PliSymbols.Sym y : all) {
            if (y.kind == PliSymbols.Kind.MEMBER) {
                // a member by its own name only where it is unambiguous: it is offered after "S."
                continue;
            }
            if (y.pos >= ws && y.pos <= ws + prefix.length()) continue; // the word being typed
            String key = y.kind + ":" + y.name.toUpperCase(Locale.ROOT);
            if (!seen.add(key)) continue;
            Item it = match(y, p);
            if (it == null) continue;
            it.inScope = y.block == null || scope.contains(y.block) || scope.isEmpty();
            if (!it.inScope) continue; // declared in another procedure: not known here
            int idx = y.block == null ? scope.size() : scope.indexOf(y.block);
            it.score += it.inScope ? 400 - Math.max(0, idx) * 20 : 0;
            switch (y.kind) {
                case PROCEDURE: case ENTRY: case EXTERNAL:
                    it.score += ctx == Context.CALL ? 600 : ctx == Context.EXPRESSION ? 120 : ctx == Context.STATEMENT ? 60 : 0;
                    break;
                case LABEL:
                    it.score += ctx == Context.GOTO ? 600 : -300;
                    break;
                default: // variables and structures
                    it.score += ctx == Context.EXPRESSION || ctx == Context.STATEMENT ? 200 : ctx == Context.CALL || ctx == Context.GOTO ? -400 : 0;
            }
            out.add(it);
        }
        if (ctx != Context.CALL && ctx != Context.GOTO) {
            for (PliSymbols.Sym b : BUILTINS.values()) {
                Item it = match(b, p);
                if (it == null) continue;
                it.score += ctx == Context.EXPRESSION ? 150 : ctx == Context.STATEMENT ? -50 : -200;
                out.add(it);
            }
            for (PliSymbols.Sym k : KEYWORDS) {
                Item it = match(k, p);
                if (it == null) continue;
                it.score += ctx == Context.STATEMENT ? 220 : ctx == Context.DECLARE_ATTRIBUTES ? 320 : 0;
                out.add(it);
            }
        }
        if (ctx == Context.STATEMENT) {
            for (PliSymbols.Sym t : SNIPPETS) {
                if (p.isEmpty() || !t.qual.startsWith(p)) continue;
                Item it = new Item(t);
                it.insert = t.doc;
                it.score = 1000 + 260 + (t.qual.equals(p) ? 30 : 0);
                out.add(it);
            }
        }
        out.sort((a, b) -> a.score != b.score ? Integer.compare(b.score, a.score) : a.sym.name.compareToIgnoreCase(b.sym.name));
        // one entry per name (a variable called COLUMN hides the keyword): the best placed one
        Set<String> names = new HashSet<>();
        out.removeIf(it -> it.sym.kind != PliSymbols.Kind.SNIPPET && !names.add(it.sym.name.toUpperCase(Locale.ROOT)));
        if (out.size() > 300) out = new ArrayList<>(out.subList(0, 300));
        return out;
    }

    /** an item if name matches: by prefix (best), or containing the typed text */
    private static Item match(PliSymbols.Sym y, String p) {
        String n = y.name.toUpperCase(Locale.ROOT);
        Item it = new Item(y);
        if (p.isEmpty()) {
            it.score = 1000;
        } else if (n.startsWith(p)) {
            it.score = 1000 + (n.equals(p) ? 50 : 0) - Math.min(40, n.length() - p.length());
        } else if (p.length() >= 2 && n.contains(p) && y.kind != PliSymbols.Kind.KEYWORD && y.kind != PliSymbols.Kind.BUILTIN) {
            it.score = 300 - n.indexOf(p);
        } else {
            return null;
        }
        return it;
    }

    // ================================================================ the language's own names

    private static final Map<String, PliSymbols.Sym> BUILTINS = new LinkedHashMap<>();
    private static final List<PliSymbols.Sym> KEYWORDS = new ArrayList<>();
    private static final List<PliSymbols.Sym> SNIPPETS = new ArrayList<>();

    static {
        try (InputStream in = Completion.class.getResourceAsStream("builtins.txt")) {
            if (in != null) {
                for (String line : new String(in.readAllBytes(), StandardCharsets.UTF_8).split("\n")) {
                    if (line.isBlank() || line.startsWith("#")) continue;
                    String[] f = line.split("\\|", 3);
                    PliSymbols.Sym b = new PliSymbols.Sym(f[0].trim(), PliSymbols.Kind.BUILTIN);
                    b.signature = f[1].trim();
                    b.doc = f.length > 2 ? f[2].trim() : "";
                    b.detail = "built-in";
                    BUILTINS.put(b.name, b);
                }
            }
        } catch (IOException ignored) {
            // no signatures
        }
        for (String n : new TreeSet<>(PliHighlighter.BUILTINS)) {
            if (BUILTINS.containsKey(n)) continue;
            PliSymbols.Sym b = new PliSymbols.Sym(n, PliSymbols.Kind.BUILTIN);
            b.detail = "built-in";
            BUILTINS.put(n, b);
        }
        for (String n : new TreeSet<>(PliHighlighter.KEYWORDS)) {
            if (BUILTINS.containsKey(n)) continue;
            PliSymbols.Sym k = new PliSymbols.Sym(n, PliSymbols.Kind.KEYWORD);
            k.detail = "keyword";
            KEYWORDS.add(k);
        }
        snippet("DO", "DO I = 1 TO N; … END;", "counting loop", "DO $0I = 1 TO N;\n   \nEND;");
        snippet("DO", "DO WHILE (…); … END;", "loop while a condition holds", "DO WHILE ($0);\n   \nEND;");
        snippet("DO", "DO; … END;", "a group of statements", "DO;\n   $0\nEND;");
        snippet("IF", "IF … THEN DO; … END;", "if, with a group", "IF $0 THEN DO;\n   \nEND;");
        snippet("IF", "IF … THEN … ELSE …", "if / else", "IF $0 THEN DO;\n   \nEND;\nELSE DO;\n   \nEND;");
        snippet("SELECT", "SELECT; WHEN … END;", "choose one of several cases", "SELECT ($0);\n   WHEN () ;\n   OTHERWISE ;\nEND;");
        snippet("PROCEDURE", "NAME: PROCEDURE(…); … END;", "a procedure", "$0NAME: PROCEDURE();\n   \nEND NAME;");
        snippet("PROC", "PROGRAM: PROCEDURE OPTIONS(MAIN);", "a main program", "$0PROG: PROCEDURE OPTIONS(MAIN);\n   \nEND PROG;");
        snippet("PUT", "PUT SKIP LIST(…);", "print values on a new line", "PUT SKIP LIST($0);");
        snippet("PUT", "PUT SKIP EDIT(…) (…);", "print with formats", "PUT SKIP EDIT($0) (A);");
        snippet("GET", "GET LIST(…);", "read values", "GET LIST($0);");
        snippet("DCL", "DECLARE … FIXED BINARY(31);", "an integer variable", "DECLARE $0 FIXED BINARY(31);");
        snippet("DECLARE", "DECLARE … CHARACTER(…) VARYING;", "a string variable", "DECLARE $0 CHARACTER(80) VARYING;");
        snippet("ON", "ON ENDFILE(SYSIN) …;", "end of input", "ON ENDFILE(SYSIN) $0;");
        snippet("ON", "ON ERROR BEGIN; … END;", "handle errors", "ON ERROR BEGIN;\n   $0\nEND;");
        snippet("BEGIN", "BEGIN; … END;", "a block", "BEGIN;\n   $0\nEND;");
    }

    private static void snippet(String trigger, String title, String what, String template) {
        PliSymbols.Sym t = new PliSymbols.Sym(title, PliSymbols.Kind.SNIPPET);
        t.qual = trigger;
        t.detail = what;
        t.doc = template;
        SNIPPETS.add(t);
    }

    // ================================================================ showing items

    private static String label(Item it) { return it.sym.signature != null && it.sym.kind != PliSymbols.Kind.BUILTIN ? it.sym.signature : it.sym.name; }

    private static String detail(Item it) {
        PliSymbols.Sym y = it.sym;
        switch (y.kind) {
            case BUILTIN: return y.signature != null ? y.signature.substring(y.name.length()) : "built-in";
            default: return y.detail == null ? "" : y.detail;
        }
    }

    private String docHtml(Item it) {
        PliSymbols.Sym y = it.sym;
        String dim = "color:" + hex(Theme.c().textDim);
        String mono = "font-family:monospace";
        switch (y.kind) {
            case BUILTIN:
                if (y.signature == null) return null;
                return "<span style='" + mono + "'><b>" + DebugView.esc(y.signature) + "</b></span><br>" + DebugView.esc(y.doc);
            case SNIPPET:
                return "<span style='" + dim + "'>" + DebugView.esc(y.detail) + "</span><pre style='" + mono + ";margin:2px 0 0 0'>"
                        + DebugView.esc(y.doc.replace("$0", "")) + "</pre>";
            case KEYWORD:
                return null;
            case EXTERNAL:
                return "<span style='" + mono + "'><b>" + DebugView.esc(y.signature != null ? y.signature : y.name) + "</b></span><br>"
                        + DebugView.esc(y.doc.isEmpty() ? y.detail : y.doc).replace("\n", "<br>");
            default: {
                String where = (y.kind == PliSymbols.Kind.MEMBER ? "member of " + y.parent + ", " : "")
                        + "line " + y.line + (y.block != null ? " in " + y.block : "") + (it.inScope ? "" : " (not visible here)");
                return "<span style='" + mono + "'><b>" + DebugView.esc(y.kind == PliSymbols.Kind.MEMBER ? y.qual : label(it)) + "</b> "
                        + DebugView.esc(y.detail) + "</span><br><span style='" + dim + "'>" + DebugView.esc(where) + "</span>";
            }
        }
    }

    private static String hex(Color c) { return String.format("#%06X", c.getRGB() & 0xFFFFFF); }

    private final class Renderer extends JComponent implements ListCellRenderer<Item> {
        private Item item;
        private boolean selected;

        public Component getListCellRendererComponent(JList<? extends Item> l, Item value, int index, boolean sel, boolean focus) {
            item = value;
            selected = sel;
            setFont(l.getFont());
            return this;
        }

        @Override
        protected void paintComponent(Graphics g0) {
            Graphics2D g = (Graphics2D) g0.create();
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            Theme t = Theme.c();
            g.setColor(selected ? t.selection : t.field);
            g.fillRect(0, 0, getWidth(), getHeight());
            // the kind: a coloured letter
            Color kc = kindColor(item.sym.kind);
            g.setColor(kc);
            g.fillRoundRect(6, 4, 16, 14, 5, 5);
            g.setColor(Color.WHITE);
            Font small = Theme.uiFont(10).deriveFont(Font.BOLD);
            g.setFont(small);
            String letter = kindLetter(item.sym.kind);
            FontMetrics sf = g.getFontMetrics();
            g.drawString(letter, 14 - sf.stringWidth(letter) / 2, 4 + (14 + sf.getAscent() - sf.getDescent()) / 2);
            g.setFont(getFont());
            FontMetrics fm = g.getFontMetrics();
            int base = (getHeight() + fm.getAscent() - fm.getDescent()) / 2;
            String name = label(item);
            g.setColor(selected ? t.selectionText : item.inScope || item.sym.block == null ? t.text : t.textDim);
            // the typed part in bold
            int typed = Math.max(0, Math.min(name.length(), editor.getCaretPosition() - wordStart));
            if (typed > 0 && name.toUpperCase(Locale.ROOT).startsWith(text(wordStart, wordStart + typed).toUpperCase(Locale.ROOT))) {
                Font b = getFont().deriveFont(Font.BOLD);
                g.setFont(b);
                g.drawString(name.substring(0, typed), 30, base);
                int w = g.getFontMetrics().stringWidth(name.substring(0, typed));
                g.setFont(getFont());
                g.drawString(name.substring(typed), 30 + w, base);
            } else {
                g.drawString(name, 30, base);
            }
            String d = detail(item);
            if (!d.isEmpty()) {
                g.setColor(t.textDim);
                Font df = Theme.uiFont(Math.max(11, getFont().getSize() - 2));
                g.setFont(df);
                FontMetrics dm = g.getFontMetrics();
                int nameEnd = 30 + fm.stringWidth(name) + 16;
                int avail = getWidth() - nameEnd - 8;
                if (avail > 30) {
                    String s = d;
                    while (s.length() > 1 && dm.stringWidth(s) > avail) s = s.substring(0, s.length() - 2) + "…";
                    g.drawString(s, getWidth() - 8 - dm.stringWidth(s), base);
                }
            }
            g.dispose();
        }

        @Override
        public Dimension getPreferredSize() { return new Dimension(200, 22); }
    }

    private static String kindLetter(PliSymbols.Kind k) {
        switch (k) {
            case VARIABLE: return "V";
            case STRUCTURE: return "S";
            case MEMBER: return "M";
            case PROCEDURE: return "P";
            case ENTRY: return "E";
            case EXTERNAL: return "X";
            case LABEL: return "L";
            case BUILTIN: return "F";
            case SNIPPET: return "T";
            default: return "K";
        }
    }

    private static Color kindColor(PliSymbols.Kind k) {
        switch (k) {
            case VARIABLE: return new Color(0x1E88A8);
            case STRUCTURE: case MEMBER: return new Color(0x00897B);
            case PROCEDURE: case ENTRY: return new Color(0xD9822B);
            case EXTERNAL: return new Color(0xB8691F);
            case LABEL: return new Color(0x78808C);
            case BUILTIN: return new Color(0x8E44AD);
            case SNIPPET: return new Color(0x2DA44E);
            default: return new Color(0x3D6FE0);
        }
    }

    // ================================================================ text

    private char charAt(int i) {
        try {
            return i >= 0 && i < editor.getDocument().getLength() ? editor.getDocument().getText(i, 1).charAt(0) : '\0';
        } catch (BadLocationException e) {
            return '\0';
        }
    }

    private String text(int a, int b) {
        try {
            a = Math.max(0, a);
            b = Math.min(editor.getDocument().getLength(), b);
            return b > a ? editor.getDocument().getText(a, b - a) : "";
        } catch (BadLocationException e) {
            return "";
        }
    }

    static boolean word(char c) { return Character.isLetterOrDigit(c) || c == '_' || c == '#' || c == '@' || c == '$'; }
}
