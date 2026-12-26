package pli.ide.examples;

import javax.swing.*;
import java.awt.*;
import java.awt.event.KeyEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;

/**
 * The Java side of calculator.pli: a Swing window with a display and a keypad.
 *
 * PL/I calls public static methods only (DCL ... ENTRY OPTIONS(JAVA)), so Swing's callbacks are
 * turned into a queue: each button press or key typed is put in it, and the PL/I program takes
 * them out one at a time with nextKey(), in its own loop. All the arithmetic is done in PL/I.
 *
 * Keys: the digits, '.', '+', '-', '*', '/', '=' and '%'; 'C' clears, 'B' deletes the last digit,
 * 'N' changes the sign, and 'Q' means the window was closed.
 *
 * build.sh compiles this class into plic.jar, so the example needs no class path.
 */
public final class CalcWindow {
    private CalcWindow() {}

    private static final BlockingQueue<String> keys = new LinkedBlockingQueue<>();
    private static JFrame frame;
    private static JLabel display;

    /** the keypad: button text and the key it sends */
    private static final String[][] PAD = {
        {"C", "C"}, {"±", "N"}, {"%", "%"}, {"÷", "/"},
        {"7", "7"}, {"8", "8"}, {"9", "9"}, {"×", "*"},
        {"4", "4"}, {"5", "5"}, {"6", "6"}, {"−", "-"},
        {"1", "1"}, {"2", "2"}, {"3", "3"}, {"+", "+"},
        {"0", "0"}, {".", "."}, {"⌫", "B"}, {"=", "="},
    };

    /** Open the window; false if there is no display (the program can then read its keys elsewhere). */
    public static boolean open(String title) {
        if (GraphicsEnvironment.isHeadless()) return false;
        try {
            SwingUtilities.invokeAndWait(() -> build(title));
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private static void build(String title) {
        frame = new JFrame(title);
        frame.setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
        frame.addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosed(WindowEvent e) { keys.offer("Q"); }
        });

        display = new JLabel("0", SwingConstants.RIGHT);
        display.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 28));
        display.setOpaque(true);
        display.setBackground(new Color(0x20, 0x24, 0x2b));
        display.setForeground(Color.WHITE);
        display.setBorder(BorderFactory.createEmptyBorder(14, 14, 14, 14));

        JPanel pad = new JPanel(new GridLayout(5, 4, 6, 6));
        pad.setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));
        Font f = new Font(Font.SANS_SERIF, Font.PLAIN, 22);
        for (String[] k : PAD) {
            JButton b = new JButton(k[0]);
            b.setFont(f);
            b.setFocusable(false); // keys typed go to the window, not to a button
            b.setPreferredSize(new Dimension(68, 54));
            if ("/*-+=".contains(k[1])) b.setForeground(new Color(0xc0, 0x50, 0x00));
            b.addActionListener(e -> keys.offer(k[1]));
            pad.add(b);
        }

        // the keyboard: digits, operators, Enter (=), Backspace, Escape (C)
        KeyboardFocusManager.getCurrentKeyboardFocusManager().addKeyEventDispatcher(e -> {
            if (e.getID() != KeyEvent.KEY_PRESSED || !frame.isActive()) return false;
            char c = e.getKeyChar();
            String k = null;
            if ("0123456789.+-*/=%".indexOf(c) >= 0) k = String.valueOf(c);
            else if (e.getKeyCode() == KeyEvent.VK_ENTER) k = "=";
            else if (e.getKeyCode() == KeyEvent.VK_BACK_SPACE) k = "B";
            else if (e.getKeyCode() == KeyEvent.VK_ESCAPE || c == 'c' || c == 'C') k = "C";
            if (k == null) return false;
            keys.offer(k);
            return true;
        });

        frame.getContentPane().add(display, BorderLayout.NORTH);
        frame.getContentPane().add(pad, BorderLayout.CENTER);
        frame.pack();
        frame.setResizable(false);
        frame.setLocationRelativeTo(null);
        frame.setVisible(true);
    }

    /** the next key pressed (it waits for one); "Q" once the window is closed */
    public static String nextKey() {
        try {
            return keys.take();
        } catch (InterruptedException e) {
            return "Q";
        }
    }

    /** show text in the display */
    public static void show(String text) {
        SwingUtilities.invokeLater(() -> display.setText(text));
    }

    /** a short message under the title bar (e.g. what the last operation was) */
    public static void status(String text) {
        SwingUtilities.invokeLater(() -> frame.setTitle(text));
    }

    public static void close() {
        SwingUtilities.invokeLater(() -> {
            if (frame != null) frame.dispose();
        });
    }
}
