package pli.ide;

import javax.swing.JComponent;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.text.BadLocationException;
import javax.swing.text.Element;
import javax.swing.text.JTextComponent;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.geom.Rectangle2D;

/** Gutter that shows line numbers beside a text component, with breakpoints and the line the debugger is at. */
final class LineNumbers extends JComponent {
    private static final int MARK = 14;
    private final JTextComponent text;
    private int errorLine = 0;
    /** the line the debugger stopped at (0: none) */
    private int execLine = 0;
    private java.util.function.Supplier<java.util.Set<Integer>> breakpoints = java.util.Set::of;
    private java.util.function.IntConsumer onToggle;
    /** a breakpoint's condition, described (null: a plain breakpoint) */
    private java.util.function.IntFunction<String> condition = l -> null;
    /** whether a line's breakpoint is a logpoint (it logs a message and does not stop) */
    private java.util.function.IntPredicate logpoint = l -> false;
    /** right-click on a line */
    private java.util.function.BiConsumer<Integer, java.awt.event.MouseEvent> onMenu;

    LineNumbers(JTextComponent text) {
        this.text = text;
        setFont(text.getFont());
        DocumentListener dl = new DocumentListener() {
            public void insertUpdate(DocumentEvent e) { changed(); }
            public void removeUpdate(DocumentEvent e) { changed(); }
            public void changedUpdate(DocumentEvent e) {}
        };
        text.getDocument().addDocumentListener(dl);
        // the editor shows another tab's document: follow it
        text.addPropertyChangeListener("document", e -> {
            if (e.getOldValue() instanceof javax.swing.text.Document) ((javax.swing.text.Document) e.getOldValue()).removeDocumentListener(dl);
            if (e.getNewValue() instanceof javax.swing.text.Document) ((javax.swing.text.Document) e.getNewValue()).addDocumentListener(dl);
            changed();
        });
        text.addCaretListener(e -> repaint());
        setToolTipText("");
        addMouseListener(new java.awt.event.MouseAdapter() {
            @Override
            public void mouseReleased(java.awt.event.MouseEvent e) {
                if (e.isPopupTrigger()) menu(e);
            }

            @Override
            public void mousePressed(java.awt.event.MouseEvent e) {
                if (e.isPopupTrigger()) {
                    menu(e);
                    return;
                }
                if (onToggle == null || !javax.swing.SwingUtilities.isLeftMouseButton(e)) return;
                int off = text.viewToModel2D(new java.awt.Point(0, e.getY()));
                if (off < 0) return;
                onToggle.accept(text.getDocument().getDefaultRootElement().getElementIndex(off) + 1);
            }
        });
    }

    private int lineAt(int y) {
        int off = text.viewToModel2D(new java.awt.Point(0, y));
        return off < 0 ? -1 : text.getDocument().getDefaultRootElement().getElementIndex(off) + 1;
    }

    private void menu(java.awt.event.MouseEvent e) {
        int line = lineAt(e.getY());
        if (onMenu != null && line > 0) onMenu.accept(line, e);
    }

    @Override
    public String getToolTipText(java.awt.event.MouseEvent e) {
        int line = lineAt(e.getY());
        if (line > 0 && breakpoints.get().contains(line)) {
            String c = condition.apply(line);
            return "<html>" + (logpoint.test(line) ? "Logpoint" : "Breakpoint") + (c != null ? " <b>" + c.replace("&", "&amp;").replace("<", "&lt;") + "</b>" : "")
                    + "<br><font color='#777777'>Click to remove it; right-click to " + (c != null ? "edit its condition" : "add a condition")
                    + "</font></html>";
        }
        return "<html>Click to set a breakpoint<br><font color='#777777'>right-click for a conditional one</font></html>";
    }

    /** conditional breakpoints: their descriptions, and what a right-click does */
    void setConditions(java.util.function.IntFunction<String> condition, java.util.function.IntPredicate logpoint,
            java.util.function.BiConsumer<Integer, java.awt.event.MouseEvent> menu) {
        this.condition = condition;
        this.logpoint = logpoint;
        this.onMenu = menu;
        repaint();
    }

    void setBreakpoints(java.util.function.Supplier<java.util.Set<Integer>> lines, java.util.function.IntConsumer toggle) {
        breakpoints = lines;
        onToggle = toggle;
        repaint();
    }

    void setExecLine(int line) {
        execLine = line;
        repaint();
    }

    void setErrorLine(int line) {
        errorLine = line;
        repaint();
    }

    private void changed() {
        revalidate();
        repaint();
    }

    @Override
    public Dimension getPreferredSize() {
        int lines = text.getDocument().getDefaultRootElement().getElementCount();
        int digits = Math.max(3, String.valueOf(lines).length());
        FontMetrics fm = getFontMetrics(getFont());
        return new Dimension(fm.charWidth('0') * digits + 18 + MARK, text.getPreferredSize().height);
    }

    @Override
    protected void paintComponent(Graphics g0) {
        Graphics2D g = (Graphics2D) g0;
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        Rectangle clip = g.getClipBounds();
        g.setColor(Theme.c().gutterBg);
        g.fillRect(clip.x, clip.y, clip.width, clip.height);
        g.setColor(Theme.c().gutterLine);
        g.drawLine(getWidth() - 1, clip.y, getWidth() - 1, clip.y + clip.height);
        g.setFont(getFont());
        FontMetrics fm = g.getFontMetrics();
        Element root = text.getDocument().getDefaultRootElement();
        int caretLine = root.getElementIndex(text.getCaretPosition());
        int start = root.getElementIndex(text.viewToModel2D(new java.awt.Point(0, clip.y)));
        int end = root.getElementIndex(text.viewToModel2D(new java.awt.Point(0, clip.y + clip.height)));
        java.util.Set<Integer> bps = breakpoints.get();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        for (int i = start; i <= end && i < root.getElementCount(); i++) {
            try {
                Rectangle2D r = text.modelToView2D(root.getElement(i).getStartOffset());
                if (r == null) continue;
                String s = String.valueOf(i + 1);
                int y = (int) (r.getY() + (r.getHeight() + fm.getAscent() - fm.getDescent()) / 2);
                if (i + 1 == errorLine) {
                    g.setColor(Theme.c().errorLine);
                    g.fillRect(0, (int) r.getY(), getWidth() - 1, (int) r.getHeight());
                    g.setColor(Theme.c().errorText);
                } else {
                    g.setColor(i == caretLine ? Theme.c().gutterCurrent : Theme.c().gutterFg);
                }
                g.drawString(s, getWidth() - 9 - fm.stringWidth(s), y);
                int cy = (int) (r.getY() + r.getHeight() / 2);
                if (bps.contains(i + 1) && logpoint.test(i + 1)) {
                    // a logpoint: a diamond
                    int[] xs = {8, 14, 8, 2}, ys = {cy - 6, cy, cy + 6, cy};
                    g.setColor(Theme.c().breakpoint);
                    g.fillPolygon(xs, ys, 4);
                    g.setColor(Theme.c().breakpointEdge);
                    g.drawPolygon(xs, ys, 4);
                    if (condition.apply(i + 1).contains(" when ") || condition.apply(i + 1).contains(" from hit ")) {
                        g.setColor(Color.WHITE);
                        g.fillRect(6, cy - 2, 5, 1);
                        g.fillRect(6, cy + 1, 5, 1);
                    }
                } else if (bps.contains(i + 1)) {
                    g.setColor(Theme.c().breakpoint);
                    g.fillOval(3, cy - 5, 10, 10);
                    g.setColor(Theme.c().breakpointEdge);
                    g.drawOval(3, cy - 5, 10, 10);
                    if (condition.apply(i + 1) != null) {
                        // a conditional breakpoint: an '=' in the dot
                        g.setColor(Color.WHITE);
                        g.fillRect(5, cy - 2, 7, 2);
                        g.fillRect(5, cy + 1, 7, 2);
                    }
                }
                if (i + 1 == execLine) {
                    g.setColor(Theme.c().execArrow);
                    g.fillPolygon(new int[] {2, 9, 14, 9, 2}, new int[] {cy - 3, cy - 3, cy, cy + 3, cy + 3}, 5);
                    g.fillRect(2, cy - 3, 7, 7);
                    g.setColor(Theme.c().execArrowEdge);
                    g.drawPolygon(new int[] {2, 9, 14, 9, 2}, new int[] {cy - 3, cy - 3, cy, cy + 3, cy + 3}, 5);
                }
            } catch (BadLocationException e) {
                // ignore
            }
        }
    }
}
