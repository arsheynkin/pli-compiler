package pli.ide;

import javax.swing.*;
import javax.swing.border.AbstractBorder;
import javax.swing.border.Border;
import javax.swing.plaf.ColorUIResource;
import javax.swing.plaf.ComponentUI;
import javax.swing.plaf.FontUIResource;
import javax.swing.plaf.basic.BasicScrollBarUI;
import javax.swing.plaf.metal.DefaultMetalTheme;
import javax.swing.plaf.metal.MetalLookAndFeel;
import java.awt.*;

/**
 * The IDE's look: a flat light or dark theme on Swing's Metal look and feel (no libraries), and the
 * colours the IDE paints with (the editor, its syntax colours, the output, the debugger).
 */
final class Theme {
    final String name;
    final boolean dark;
    // the frame
    final Color window, panel, header, border, text, textDim, accent, accentText, selection, selectionText, hover, pressed,
            field, tooltip;
    // the editor
    final Color editorBg, editorFg, caret, editorSel, currentLine, gutterBg, gutterFg, gutterCurrent, gutterLine, errorLine,
            errorText, execLine, execArrow, execArrowEdge, breakpoint, breakpointEdge, match, matchCurrent, bracket;
    // syntax
    final Color keyword, builtin, string, number, comment;
    // the output
    final Color consoleBg, out, err, sys, in, warn, ok, logFg, logBg;
    // the debugger and the project view
    final Color changed, good, bad, stale;

    private Theme(String name, boolean dark, int... c) {
        this.name = name;
        this.dark = dark;
        int i = 0;
        window = new Color(c[i++]);
        panel = new Color(c[i++]);
        header = new Color(c[i++]);
        border = new Color(c[i++]);
        text = new Color(c[i++]);
        textDim = new Color(c[i++]);
        accent = new Color(c[i++]);
        accentText = new Color(c[i++]);
        selection = new Color(c[i++]);
        selectionText = new Color(c[i++]);
        hover = new Color(c[i++]);
        pressed = new Color(c[i++]);
        field = new Color(c[i++]);
        tooltip = new Color(c[i++]);
        editorBg = new Color(c[i++]);
        editorFg = new Color(c[i++]);
        caret = new Color(c[i++]);
        editorSel = new Color(c[i++]);
        currentLine = new Color(c[i++]);
        gutterBg = new Color(c[i++]);
        gutterFg = new Color(c[i++]);
        gutterCurrent = new Color(c[i++]);
        gutterLine = new Color(c[i++]);
        errorLine = new Color(c[i++]);
        errorText = new Color(c[i++]);
        execLine = new Color(c[i++]);
        execArrow = new Color(c[i++]);
        execArrowEdge = new Color(c[i++]);
        breakpoint = new Color(c[i++]);
        breakpointEdge = new Color(c[i++]);
        match = new Color(c[i++]);
        matchCurrent = new Color(c[i++]);
        bracket = new Color(c[i++]);
        keyword = new Color(c[i++]);
        builtin = new Color(c[i++]);
        string = new Color(c[i++]);
        number = new Color(c[i++]);
        comment = new Color(c[i++]);
        consoleBg = new Color(c[i++]);
        out = new Color(c[i++]);
        err = new Color(c[i++]);
        sys = new Color(c[i++]);
        in = new Color(c[i++]);
        warn = new Color(c[i++]);
        ok = new Color(c[i++]);
        logFg = new Color(c[i++]);
        logBg = new Color(c[i++]);
        changed = new Color(c[i++]);
        good = new Color(c[i++]);
        bad = new Color(c[i++]);
        stale = new Color(c[i++]);
    }

    static final Theme LIGHT = new Theme("Light", false,
            // window panel header border text textDim accent accentText selection selectionText hover pressed field tooltip
            0xF5F6F8, 0xF5F6F8, 0xECEEF2, 0xD9DCE3, 0x1F2328, 0x6B7280, 0x2F6FEB, 0xFFFFFF, 0xD7E6FC, 0x1F2328, 0xE4E7EC, 0xD5D9E0,
            0xFFFFFF, 0xFFFFFF,
            // editorBg editorFg caret editorSel currentLine gutterBg gutterFg gutterCurrent gutterLine errorLine errorText
            0xFFFFFF, 0x1F2328, 0x1F2328, 0xB4D5FE, 0xF3F6FB, 0xFFFFFF, 0xA0A7B4, 0x30363D, 0xEDEFF3, 0xFDE4E4, 0xC62828,
            // execLine execArrow execArrowEdge breakpoint breakpointEdge match matchCurrent bracket
            0xFFF4C2, 0xF5B301, 0x9A6B00, 0xE5484D, 0xA4161A, 0xFFE58A, 0xFFB648, 0xC9D7EE,
            // keyword builtin string number comment
            0x0033B3, 0x871094, 0x067D17, 0x1750EB, 0x8C8C8C,
            // consoleBg out err sys in warn ok logFg logBg
            0xFBFBFC, 0x1F2328, 0xC62828, 0x5B6BC0, 0x2E7D32, 0xB26A00, 0x2E7D32, 0x00796B, 0xE0F2F1,
            // changed good bad stale
            0xD32F2F, 0x1B7F3B, 0xC62828, 0x9AA0AA);

    static final Theme DARK = new Theme("Dark", true,
            0x1E1F22, 0x2B2D30, 0x26282B, 0x3C3F44, 0xDFE1E5, 0x8C9098, 0x3D7EFF, 0xFFFFFF, 0x2E436E, 0xFFFFFF, 0x393B40, 0x45484E,
            0x1E1F22, 0x393B40,
            0x1E1F22, 0xBCBEC4, 0xE6E6E6, 0x214283, 0x26282E, 0x1E1F22, 0x5F636B, 0xA9ADB5, 0x2B2D30, 0x4A2526, 0xF26D6D,
            0x4A4320, 0xF5B301, 0x9A6B00, 0xE5484D, 0x8E1B1E, 0x5C4F14, 0x8A6A00, 0x3B4A63,
            0xCF8E6D, 0xC77DBB, 0x6AAB73, 0x2AACB8, 0x7A7E85,
            0x1A1B1E, 0xBCBEC4, 0xF26D6D, 0x8C9BE6, 0x6AAB73, 0xE0A645, 0x6AAB73, 0x4DD0C2, 0x16332F,
            0xF26D6D, 0x6AAB73, 0xF26D6D, 0x6F737A);

    private static Theme current = LIGHT;

    static Theme c() { return current; }

    static Theme byName(String n) { return "Dark".equalsIgnoreCase(n) ? DARK : LIGHT; }

    // ================================================================ the look and feel

    static Font uiFont(int size) {
        String[] candidates = {"Inter", "Segoe UI", "SF Pro Text", "Noto Sans", "Cantarell", "Ubuntu", "DejaVu Sans"};
        java.util.Set<String> have = new java.util.HashSet<>(java.util.Arrays.asList(
                GraphicsEnvironment.getLocalGraphicsEnvironment().getAvailableFontFamilyNames()));
        for (String c : candidates) if (have.contains(c)) return new Font(c, Font.PLAIN, size);
        return new Font(Font.SANS_SERIF, Font.PLAIN, size);
    }

    /** make t the look of every Swing component (call updateComponentTreeUI on open windows afterwards) */
    static void install(Theme t) {
        current = t;
        FontUIResource f = new FontUIResource(uiFont(13));
        MetalLookAndFeel.setCurrentTheme(new DefaultMetalTheme() {
            @Override public String getName() { return "PL/I " + t.name; }
            @Override protected javax.swing.plaf.ColorUIResource getPrimary1() { return res(t.accent); }
            @Override protected javax.swing.plaf.ColorUIResource getPrimary2() { return res(t.selection); }
            @Override protected javax.swing.plaf.ColorUIResource getPrimary3() { return res(t.selection); }
            @Override protected javax.swing.plaf.ColorUIResource getSecondary1() { return res(t.border); }
            @Override protected javax.swing.plaf.ColorUIResource getSecondary2() { return res(t.border); }
            @Override protected javax.swing.plaf.ColorUIResource getSecondary3() { return res(t.panel); }
            @Override protected javax.swing.plaf.ColorUIResource getBlack() { return res(t.text); }
            @Override protected javax.swing.plaf.ColorUIResource getWhite() { return res(t.field); }
            @Override public ColorUIResource getControlTextColor() { return res(t.text); }
            @Override public ColorUIResource getMenuForeground() { return res(t.text); }
            @Override public ColorUIResource getMenuSelectedBackground() { return res(t.selection); }
            @Override public ColorUIResource getMenuSelectedForeground() { return res(t.selectionText); }
            @Override public ColorUIResource getSystemTextColor() { return res(t.text); }
            @Override public ColorUIResource getUserTextColor() { return res(t.text); }
            @Override public ColorUIResource getInactiveControlTextColor() { return res(t.textDim); }
            @Override public ColorUIResource getInactiveSystemTextColor() { return res(t.textDim); }
            @Override public ColorUIResource getTextHighlightColor() { return res(t.editorSel); }
            @Override public ColorUIResource getHighlightedTextColor() { return res(t.text); }
            @Override public ColorUIResource getAcceleratorForeground() { return res(t.textDim); }
            @Override public ColorUIResource getAcceleratorSelectedForeground() { return res(t.textDim); }
            @Override public ColorUIResource getFocusColor() { return res(t.accent); }
            @Override public ColorUIResource getSeparatorForeground() { return res(t.border); }
            @Override public ColorUIResource getSeparatorBackground() { return res(t.panel); }
            @Override public FontUIResource getControlTextFont() { return f; }
            @Override public FontUIResource getSystemTextFont() { return f; }
            @Override public FontUIResource getUserTextFont() { return f; }
            @Override public FontUIResource getMenuTextFont() { return f; }
            @Override public FontUIResource getWindowTitleFont() { return f; }
            @Override public FontUIResource getSubTextFont() { return new FontUIResource(f.deriveFont(11f)); }
        });
        try {
            UIManager.setLookAndFeel(new MetalLookAndFeel());
        } catch (UnsupportedLookAndFeelException e) {
            return;
        }
        UIDefaults d = UIManager.getDefaults();
        // no gradients or bevels: flat
        for (String k : new String[] {"Button.gradient", "ToggleButton.gradient", "CheckBox.gradient", "RadioButton.gradient",
                "ScrollBar.gradient", "MenuBar.gradient", "Slider.gradient", "Slider.focusGradient", "Label.gradient"})
            d.put(k, null);
        d.put("Panel.background", res(t.panel));
        d.put("control", res(t.panel));
        d.put("OptionPane.background", res(t.panel));
        d.put("OptionPane.messageForeground", res(t.text));
        d.put("Label.foreground", res(t.text));
        d.put("Label.disabledForeground", res(t.textDim));
        d.put("Button.background", res(t.dark ? t.hover : t.field));
        d.put("Button.foreground", res(t.text));
        d.put("Button.select", res(t.pressed));
        d.put("Button.focus", res(new Color(0, 0, 0, 0)));
        d.put("Button.border", new javax.swing.plaf.BorderUIResource(new Round(t.border, 6, new Insets(4, 10, 4, 10))));
        d.put("Button.disabledText", res(t.textDim));
        d.put("ToggleButton.background", res(t.panel));
        d.put("ToggleButton.select", res(t.selection));
        d.put("ToggleButton.border", new javax.swing.plaf.BorderUIResource(new Round(t.border, 6, new Insets(3, 6, 3, 6))));
        d.put("CheckBox.background", res(t.panel));
        d.put("RadioButton.background", res(t.panel));
        d.put("CheckBox.focus", res(new Color(0, 0, 0, 0)));
        d.put("ToolBar.background", res(t.panel));
        d.put("ToolBar.border", BorderFactory.createEmptyBorder());
        d.put("MenuBar.background", res(t.panel));
        d.put("MenuBar.border", BorderFactory.createMatteBorder(0, 0, 1, 0, t.border));
        d.put("Menu.background", res(t.panel));
        d.put("Menu.selectionBackground", res(t.selection));
        d.put("Menu.selectionForeground", res(t.selectionText));
        d.put("MenuItem.background", res(t.field));
        d.put("MenuItem.selectionBackground", res(t.selection));
        d.put("MenuItem.selectionForeground", res(t.selectionText));
        d.put("MenuItem.border", BorderFactory.createEmptyBorder(4, 6, 4, 10));
        d.put("Menu.border", BorderFactory.createEmptyBorder(4, 6, 4, 6));
        d.put("CheckBoxMenuItem.background", res(t.field));
        d.put("CheckBoxMenuItem.selectionBackground", res(t.selection));
        d.put("CheckBoxMenuItem.border", BorderFactory.createEmptyBorder(4, 6, 4, 10));
        d.put("RadioButtonMenuItem.background", res(t.field));
        d.put("RadioButtonMenuItem.selectionBackground", res(t.selection));
        d.put("RadioButtonMenuItem.border", BorderFactory.createEmptyBorder(4, 6, 4, 10));
        d.put("PopupMenu.background", res(t.field));
        d.put("PopupMenu.border", new javax.swing.plaf.BorderUIResource(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(t.border), BorderFactory.createEmptyBorder(3, 0, 3, 0))));
        d.put("Separator.foreground", res(t.border));
        d.put("Separator.background", res(t.field));
        d.put("PopupMenuSeparatorUI", "javax.swing.plaf.basic.BasicPopupMenuSeparatorUI");
        Border field = new javax.swing.plaf.BorderUIResource(new Round(t.border, 5, new Insets(4, 6, 4, 6)));
        for (String k : new String[] {"TextField", "FormattedTextField", "PasswordField"}) {
            d.put(k + ".border", field);
            d.put(k + ".background", res(t.field));
            d.put(k + ".foreground", res(t.text));
            d.put(k + ".caretForeground", res(t.caret));
            d.put(k + ".selectionBackground", res(t.editorSel));
            d.put(k + ".selectionForeground", res(t.text));
            d.put(k + ".inactiveBackground", res(t.panel));
        }
        for (String k : new String[] {"TextArea", "TextPane", "EditorPane"}) {
            d.put(k + ".background", res(t.field));
            d.put(k + ".foreground", res(t.text));
            d.put(k + ".caretForeground", res(t.caret));
            d.put(k + ".selectionBackground", res(t.editorSel));
            d.put(k + ".selectionForeground", res(t.text));
            d.put(k + ".inactiveForeground", res(t.text));
        }
        d.put("Spinner.border", field);
        d.put("Spinner.background", res(t.field));
        d.put("ComboBox.background", res(t.field));
        d.put("ComboBox.foreground", res(t.text));
        d.put("ComboBox.selectionBackground", res(t.selection));
        d.put("ComboBox.selectionForeground", res(t.selectionText));
        d.put("List.background", res(t.field));
        d.put("List.foreground", res(t.text));
        d.put("List.selectionBackground", res(t.selection));
        d.put("List.selectionForeground", res(t.selectionText));
        d.put("List.focusCellHighlightBorder", BorderFactory.createEmptyBorder(1, 1, 1, 1));
        d.put("Tree.background", res(t.field));
        d.put("Tree.textBackground", res(t.field));
        d.put("Tree.foreground", res(t.text));
        d.put("Tree.textForeground", res(t.text));
        d.put("Tree.selectionBackground", res(t.selection));
        d.put("Tree.selectionForeground", res(t.selectionText));
        d.put("Tree.selectionBorderColor", res(t.selection));
        d.put("Tree.line", res(t.field));
        d.put("Tree.hash", res(t.field));
        d.put("Tree.paintLines", Boolean.FALSE);
        d.put("Tree.rowHeight", 22);
        d.put("Tree.collapsedIcon", new Chevron(false, t.textDim));
        d.put("Tree.expandedIcon", new Chevron(true, t.textDim));
        d.put("Table.background", res(t.field));
        d.put("Table.foreground", res(t.text));
        d.put("Table.selectionBackground", res(t.selection));
        d.put("Table.selectionForeground", res(t.selectionText));
        d.put("Table.gridColor", res(t.border));
        d.put("Table.focusCellHighlightBorder", BorderFactory.createEmptyBorder(1, 1, 1, 1));
        d.put("TableHeader.background", res(t.header));
        d.put("TableHeader.foreground", res(t.textDim));
        d.put("TableHeader.cellBorder", new javax.swing.plaf.BorderUIResource(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(0, 0, 1, 1, t.border), BorderFactory.createEmptyBorder(3, 6, 3, 6))));
        d.put("ScrollPane.border", BorderFactory.createEmptyBorder());
        d.put("ScrollPane.background", res(t.field));
        d.put("Viewport.background", res(t.field));
        d.put("ScrollBarUI", SlimScrollBarUI.class.getName());
        d.put(SlimScrollBarUI.class.getName(), SlimScrollBarUI.class);
        d.put("ScrollBar.width", 11);
        d.put("SplitPane.background", res(t.panel));
        d.put("SplitPane.border", BorderFactory.createEmptyBorder());
        d.put("SplitPaneDivider.border", BorderFactory.createEmptyBorder());
        d.put("SplitPane.dividerFocusColor", res(t.border));
        d.put("SplitPaneDivider.draggingColor", res(t.border));
        d.put("TabbedPane.background", res(t.panel));
        d.put("TabbedPane.selected", res(t.field));
        d.put("TabbedPane.contentAreaColor", res(t.field));
        d.put("ToolTip.background", res(t.tooltip));
        d.put("ToolTip.foreground", res(t.text));
        d.put("ToolTip.border", new javax.swing.plaf.BorderUIResource(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(t.border), BorderFactory.createEmptyBorder(4, 6, 4, 6))));
        d.put("TitledBorder.titleColor", res(t.textDim));
        d.put("TitledBorder.border", new javax.swing.plaf.BorderUIResource(BorderFactory.createLineBorder(t.border)));
        d.put("ProgressBar.foreground", res(t.accent));
        d.put("FileChooser.listViewBackground", res(t.field));
    }

    private static ColorUIResource res(Color c) { return new ColorUIResource(c); }

    // ================================================================ pieces of the look

    /** a rounded line border with padding */
    static final class Round extends AbstractBorder {
        private final Color color;
        private final int arc;
        private final Insets pad;

        Round(Color color, int arc, Insets pad) {
            this.color = color;
            this.arc = arc;
            this.pad = pad;
        }

        @Override
        public void paintBorder(Component c, Graphics g0, int x, int y, int w, int h) {
            Graphics2D g = (Graphics2D) g0.create();
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            boolean focus = c instanceof JTextField && c.hasFocus();
            g.setColor(focus ? Theme.c().accent : color);
            g.drawRoundRect(x, y, w - 1, h - 1, arc, arc);
            g.dispose();
        }

        @Override
        public Insets getBorderInsets(Component c) { return new Insets(pad.top, pad.left, pad.bottom, pad.right); }

        @Override
        public Insets getBorderInsets(Component c, Insets i) {
            i.set(pad.top, pad.left, pad.bottom, pad.right);
            return i;
        }
    }

    /** a tree's expand arrow: a thin chevron */
    static final class Chevron implements Icon {
        private final boolean down;
        private final Color color;

        Chevron(boolean down, Color color) {
            this.down = down;
            this.color = color;
        }

        public void paintIcon(Component c, Graphics g0, int x, int y) {
            Graphics2D g = (Graphics2D) g0.create();
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setColor(color);
            g.setStroke(new BasicStroke(1.5f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            if (down) g.drawPolyline(new int[] {x + 3, x + 7, x + 11}, new int[] {y + 5, y + 9, y + 5}, 3);
            else g.drawPolyline(new int[] {x + 5, x + 9, x + 5}, new int[] {y + 3, y + 7, y + 11}, 3);
            g.dispose();
        }

        public int getIconWidth() { return 14; }

        public int getIconHeight() { return 14; }
    }

    /** a scroll bar with a thin rounded thumb and no arrows */
    public static final class SlimScrollBarUI extends BasicScrollBarUI {
        public static ComponentUI createUI(JComponent c) { return new SlimScrollBarUI(); }

        @Override
        protected void configureScrollBarColors() {
            thumbColor = Theme.c().dark ? new Color(0x55585E) : new Color(0xC4C8CF);
            trackColor = Theme.c().field;
        }

        private static JButton none() {
            JButton b = new JButton();
            b.setPreferredSize(new Dimension(0, 0));
            b.setMinimumSize(new Dimension(0, 0));
            b.setMaximumSize(new Dimension(0, 0));
            return b;
        }

        @Override
        protected JButton createDecreaseButton(int orientation) { return none(); }

        @Override
        protected JButton createIncreaseButton(int orientation) { return none(); }

        @Override
        protected void paintTrack(Graphics g, JComponent c, Rectangle r) {
            g.setColor(c.getParent() != null ? c.getParent().getBackground() : trackColor);
            g.fillRect(r.x, r.y, r.width, r.height);
        }

        @Override
        protected void paintThumb(Graphics g0, JComponent c, Rectangle r) {
            if (r.isEmpty() || !scrollbar.isEnabled()) return;
            Graphics2D g = (Graphics2D) g0.create();
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setColor(isThumbRollover() || isDragging ? (Theme.c().dark ? new Color(0x707379) : new Color(0xA3A9B3)) : thumbColor);
            int pad = 3;
            if (scrollbar.getOrientation() == JScrollBar.VERTICAL)
                g.fillRoundRect(r.x + pad, r.y + 2, r.width - 2 * pad, r.height - 4, r.width - 2 * pad, r.width - 2 * pad);
            else
                g.fillRoundRect(r.x + 2, r.y + pad, r.width - 4, r.height - 2 * pad, r.height - 2 * pad, r.height - 2 * pad);
            g.dispose();
        }

        @Override
        protected Dimension getMinimumThumbSize() { return new Dimension(11, 28); }
    }
}
