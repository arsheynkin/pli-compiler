package pli.ide;

import javax.swing.*;
import java.awt.*;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.event.MouseWheelEvent;
import java.util.ArrayList;
import java.util.List;

/** The editor's tabs: one per open file, flat, with a close button (a dot while it has unsaved changes). */
final class TabStrip extends JComponent {
    interface Host {
        int count();
        String title(int i);
        String tooltip(int i);
        boolean modified(int i);
        int selected();
        void select(int i);
        void close(int i);
        /** right-click on tab i */
        void menu(int i, MouseEvent e);
    }

    private final Host host;
    private final List<Rectangle> bounds = new ArrayList<>();
    private int hover = -1;
    private boolean hoverClose;
    private int scroll;

    TabStrip(Host host) {
        this.host = host;
        setFont(Theme.uiFont(13));
        setToolTipText("");
        MouseAdapter m = new MouseAdapter() {
            @Override
            public void mousePressed(MouseEvent e) {
                int i = at(e.getPoint());
                if (i < 0) return;
                if (SwingUtilities.isMiddleMouseButton(e)) {
                    host.close(i);
                } else if (e.isPopupTrigger()) {
                    host.menu(i, e);
                } else if (SwingUtilities.isLeftMouseButton(e)) {
                    if (onClose(i, e.getPoint())) host.close(i);
                    else host.select(i);
                }
            }

            @Override
            public void mouseReleased(MouseEvent e) {
                int i = at(e.getPoint());
                if (i >= 0 && e.isPopupTrigger()) host.menu(i, e);
            }

            @Override
            public void mouseMoved(MouseEvent e) {
                int i = at(e.getPoint());
                boolean c = i >= 0 && onClose(i, e.getPoint());
                if (i != hover || c != hoverClose) {
                    hover = i;
                    hoverClose = c;
                    repaint();
                }
            }

            @Override
            public void mouseExited(MouseEvent e) {
                hover = -1;
                hoverClose = false;
                repaint();
            }

            @Override
            public void mouseWheelMoved(MouseWheelEvent e) {
                scroll = Math.max(0, Math.min(maxScroll(), scroll + e.getWheelRotation() * 40));
                repaint();
            }
        };
        addMouseListener(m);
        addMouseMotionListener(m);
        addMouseWheelListener(m);
    }

    @Override
    public Dimension getPreferredSize() { return new Dimension(100, 34); }

    @Override
    public String getToolTipText(MouseEvent e) {
        int i = at(e.getPoint());
        if (i < 0) return null;
        return onClose(i, e.getPoint()) ? "Close (Ctrl+W)" : host.tooltip(i);
    }

    private int at(Point p) {
        for (int i = 0; i < bounds.size(); i++) if (bounds.get(i).contains(p)) return i;
        return -1;
    }

    private boolean onClose(int i, Point p) {
        Rectangle r = bounds.get(i);
        return p.x >= r.x + r.width - 26 && p.x <= r.x + r.width - 6;
    }

    private int totalWidth() {
        FontMetrics fm = getFontMetrics(getFont());
        int w = 0;
        for (int i = 0; i < host.count(); i++) w += tabWidth(fm, i);
        return w;
    }

    private int maxScroll() { return Math.max(0, totalWidth() - getWidth()); }

    private int tabWidth(FontMetrics fm, int i) {
        // measured in bold: the selected tab's title is bold
        FontMetrics b = getFontMetrics(getFont().deriveFont(Font.BOLD));
        return Math.max(90, b.stringWidth(host.title(i)) + 52);
    }

    /** make the selected tab visible */
    void reveal() {
        FontMetrics fm = getFontMetrics(getFont());
        int x = 0;
        for (int i = 0; i < host.count(); i++) {
            int w = tabWidth(fm, i);
            if (i == host.selected()) {
                if (x < scroll) scroll = x;
                else if (x + w > scroll + getWidth() && getWidth() > 0) scroll = x + w - getWidth();
            }
            x += w;
        }
        scroll = Math.max(0, Math.min(scroll, maxScroll()));
        repaint();
    }

    @Override
    protected void paintComponent(Graphics g0) {
        Graphics2D g = (Graphics2D) g0.create();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        Theme t = Theme.c();
        g.setColor(t.header);
        g.fillRect(0, 0, getWidth(), getHeight());
        g.setColor(t.border);
        g.drawLine(0, getHeight() - 1, getWidth(), getHeight() - 1);
        g.setFont(getFont());
        FontMetrics fm = g.getFontMetrics();
        bounds.clear();
        int x = -scroll, h = getHeight();
        for (int i = 0; i < host.count(); i++) {
            int w = tabWidth(fm, i);
            Rectangle r = new Rectangle(x, 0, w, h);
            bounds.add(r);
            boolean sel = i == host.selected();
            if (sel) {
                g.setColor(t.editorBg);
                g.fillRect(x, 0, w, h);
                g.setColor(t.accent);
                g.fillRect(x, 0, w, 2);
            } else if (i == hover) {
                g.setColor(t.hover);
                g.fillRect(x, 0, w, h - 1);
            }
            g.setColor(t.border);
            g.drawLine(x + w - 1, 6, x + w - 1, h - 7);
            g.setColor(sel ? t.text : t.textDim);
            g.setFont(sel ? getFont().deriveFont(Font.BOLD) : getFont());
            g.drawString(clip(g.getFontMetrics(), host.title(i), w - 46), x + 14, (h + fm.getAscent() - fm.getDescent()) / 2);
            // close button, or a dot for unsaved changes
            int cx = x + w - 16, cy = h / 2;
            if (i == hover && hoverClose) {
                g.setColor(t.pressed);
                g.fillRoundRect(cx - 8, cy - 8, 16, 16, 6, 6);
            }
            if (host.modified(i) && !(i == hover)) {
                g.setColor(sel ? t.text : t.textDim);
                g.fillOval(cx - 4, cy - 4, 8, 8);
            } else if (sel || i == hover) {
                g.setColor(i == hover && hoverClose ? t.text : t.textDim);
                g.setStroke(new BasicStroke(1.4f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                g.drawLine(cx - 4, cy - 4, cx + 4, cy + 4);
                g.drawLine(cx + 4, cy - 4, cx - 4, cy + 4);
            }
            x += w;
        }
        g.dispose();
    }

    private static String clip(FontMetrics fm, String s, int w) {
        if (fm.stringWidth(s) <= w) return s;
        while (s.length() > 1 && fm.stringWidth(s + "…") > w) s = s.substring(0, s.length() - 1);
        return s + "…";
    }
}
