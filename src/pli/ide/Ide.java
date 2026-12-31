package pli.ide;

import pli.compiler.Compiler;
import pli.compiler.Deps;

import javax.swing.*;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.filechooser.FileNameExtensionFilter;
import javax.swing.text.*;
import javax.swing.undo.CannotRedoException;
import javax.swing.undo.CannotUndoException;
import javax.swing.undo.UndoManager;
import java.awt.*;
import java.awt.event.*;
import java.awt.geom.Rectangle2D;
import java.io.*;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.prefs.Preferences;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** A small IDE for PL/I: edit, compile, run, with a bundle of example programs. */
public final class Ide extends JFrame {
    private static final String TITLE = "PL/I IDE";

    private final JTextPane editor;
    private Completion completion;
    /** the document of the tab shown (each tab has its own) */
    private StyledDocument doc;
    private final LineNumbers gutter;
    private final PliHighlighter highlighter = new PliHighlighter();
    private final Timer highlightTimer;
    private UndoManager undo = new UndoManager();
    private boolean highlighting = false;

    private final JTextPane console = new JTextPane();
    private final StyledDocument cdoc = console.getStyledDocument();
    private final SimpleAttributeSet sOut = new SimpleAttributeSet(), sErr = new SimpleAttributeSet(),
            sSys = new SimpleAttributeSet(), sIn = new SimpleAttributeSet(), sWarn = new SimpleAttributeSet(),
            sOk = new SimpleAttributeSet(), sLog = new SimpleAttributeSet();
    /** the last thing shown was a logpoint's message: the program's next output starts a new line */
    private boolean afterLog = false;

    private final JTextField input = new JTextField();
    private final JButton sendBtn = new JButton("Send");
    private final JButton eofBtn = new JButton("End input");
    private final JButton runBtn = new JButton("▶ Run");
    private final JButton compileBtn = new JButton("Compile");
    private final JButton stopBtn = new JButton("■ Stop");
    private final JLabel status = new JLabel(" ");
    private final JLabel caretInfo = new JLabel(" ");

    private File currentFile;
    /** where the external procedures the program calls are looked for (absolute paths; saved as NAME.deps) */
    private List<Path> deps = new ArrayList<>();
    /** the Java class path: jars and folders of the classes its OPTIONS(JAVA) entries call (java: lines of NAME.deps) */
    private List<Path> javaPath = new ArrayList<>();
    /** the dependencies changed since NAME.deps was last written */
    private boolean depsChanged;
    private final JButton depsBtn = new JButton("Dependencies");
    private ProjectView project;

    // the debugger
    private Debugger dbg;
    private DebugView debugView;
    private JSplitPane debugSplit, editorSplit;
    private final JButton debugBtn = new JButton("Debug");
    private boolean debugPaused;
    private Object execHighlight;
    /** breakpoints of the file in the editor: positions that move with the text */
    private List<Position> breakpoints = new ArrayList<>();
    /** the conditions of conditional breakpoints (by their position) */
    private Map<Position, Debugger.BpSpec> bpConditions = new java.util.IdentityHashMap<>();

    /** an open file: the editor shows one tab's document; the fields above are the shown tab's */
    private static final class Tab {
        File file;
        String name;
        boolean modified;
        StyledDocument doc;
        UndoManager undo = new UndoManager();
        List<Path> deps = new ArrayList<>();
        List<Path> javaPath = new ArrayList<>();
        boolean depsChanged;
        List<Position> bps = new ArrayList<>();
        Map<Position, Debugger.BpSpec> conds = new java.util.IdentityHashMap<>();
        int caret;
        Point view = new Point();
        /** the theme its syntax colours are in */
        Theme styled;
    }

    private final List<Tab> tabs = new ArrayList<>();
    private Tab tab;
    private TabStrip tabStrip;
    private FindBar findBar;
    private JScrollPane editorScroll;
    private final JLabel runState = new JLabel();
    private JPopupMenu examplesPopup;
    private int fontSize;
    /** where the brackets matching the one at the caret are (or -1) */
    private int bracketA = -1, bracketB = -1;
    /** a file opened from the project view does not move the project to its folder */
    private boolean openingFromProject;
    private JSplitPane projectSplit;
    private final JCheckBoxMenuItem projectToggle = new JCheckBoxMenuItem("Project View");
    private String displayName = "untitled.pli";
    private boolean modified = false;
    private Object errorHighlight;

    private volatile Process process;
    private Writer processIn;
    private final Path workRoot;
    private final Preferences prefs = Preferences.userNodeForPackage(Ide.class);

    public static void main(String[] args) {
        System.setProperty("awt.useSystemAAFontSettings", "on");
        SwingUtilities.invokeLater(() -> {
            Theme.install(Theme.byName(Preferences.userNodeForPackage(Ide.class).get("theme", "Light")));
            Ide ide = new Ide();
            ide.setVisible(true);
            boolean restored = ide.restoreSession();
            if (args.length > 0) ide.openFile(new File(args[0]));
            else if (!restored) ide.loadExample("hello.pli", "Hello, World");
        });
    }

    private Ide() {
        super(TITLE);
        try {
            workRoot = Files.createTempDirectory("pli-ide");
            workRoot.toFile().deleteOnExit();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        Font mono = monoFont(14);

        // ---------------------------------------------------------- editor
        fontSize = prefs.getInt("fontSize", 14);
        mono = monoFont(fontSize);
        editor = new JTextPane() {
            @Override
            public boolean getScrollableTracksViewportWidth() {
                return getUI().getPreferredSize(this).width <= getParent().getSize().width;
            }

            @Override
            protected void paintComponent(Graphics g) {
                // the background, the caret's line and the matching brackets under the text
                g.setColor(getBackground());
                g.fillRect(0, 0, getWidth(), getHeight());
                try {
                    if (getSelectionStart() == getSelectionEnd()) {
                        Rectangle2D r = modelToView2D(getCaretPosition());
                        if (r != null) {
                            g.setColor(Theme.c().currentLine);
                            g.fillRect(0, (int) r.getY(), getWidth(), (int) r.getHeight());
                        }
                    }
                    for (int b : new int[] {bracketA, bracketB}) {
                        if (b < 0 || b >= getDocument().getLength()) continue;
                        Rectangle2D r = modelToView2D(b), r2 = modelToView2D(b + 1);
                        if (r == null || r2 == null) continue;
                        int w = Math.max(2, (int) (r2.getX() - r.getX()));
                        g.setColor(Theme.c().bracket);
                        g.fillRect((int) r.getX(), (int) r.getY(), w, (int) r.getHeight());
                    }
                } catch (BadLocationException ignored) {
                    // the text changed
                }
                super.paintComponent(g);
            }
        };
        editor.setOpaque(false);
        editor.setFont(mono);
        editor.setMargin(new Insets(4, 8, 4, 8));
        editor.setFocusTraversalKeysEnabled(false);
        // the first tab
        tab = newTab("untitled.pli");
        tabs.add(tab);
        showTab(tab);
        gutter = new LineNumbers(editor);
        completion = new Completion(editor, new Completion.Source() {
            public List<Path> deps() { return deps; }

            public File file() { return currentFile; }
        });
        completion.setAuto(prefs.getBoolean("autoComplete", true));
        gutter.setBreakpoints(this::breakpointLines, this::toggleBreakpoint);
        gutter.setConditions(line -> {
            Debugger.BpSpec s = breakpointSpecs().get(line);
            return s == null || s.plain() ? null : s.describe();
        }, line -> {
            Debugger.BpSpec s = breakpointSpecs().get(line);
            return s != null && s.logpoint();
        }, this::breakpointMenu);
        highlightTimer = new Timer(150, e -> rehighlight());
        highlightTimer.setRepeats(false);
        editor.addCaretListener(e -> {
            updateCaretInfo();
            matchBrackets();
            editor.repaint();
        });
        installEditorKeys();

        editorScroll = new JScrollPane(editor);
        editorScroll.setRowHeaderView(gutter);
        editorScroll.getVerticalScrollBar().setUnitIncrement(16);
        editorScroll.setBorder(BorderFactory.createEmptyBorder());
        // Ctrl+wheel zooms
        editorScroll.addMouseWheelListener(e -> {
            if (e.isControlDown()) {
                zoom(e.getWheelRotation() < 0 ? 1 : -1);
                return;
            }
            JScrollBar bar = e.isShiftDown() ? editorScroll.getHorizontalScrollBar() : editorScroll.getVerticalScrollBar();
            bar.setValue(bar.getValue() + e.getUnitsToScroll() * bar.getUnitIncrement());
        });
        editorScroll.setWheelScrollingEnabled(false);
        tabStrip = new TabStrip(tabHost());
        findBar = new FindBar(editor, editor::requestFocusInWindow);
        JPanel editorTop = new JPanel(new BorderLayout());
        editorTop.add(tabStrip, BorderLayout.NORTH);
        editorTop.add(findBar, BorderLayout.SOUTH);
        JPanel editorPanel = new JPanel(new BorderLayout());
        editorPanel.add(editorTop, BorderLayout.NORTH);
        editorPanel.add(editorScroll, BorderLayout.CENTER);

        // ---------------------------------------------------------- console
        console.setEditable(false);
        console.setFont(monoFont(fontSize - 1));
        console.setMargin(new Insets(4, 8, 4, 8));
        StyleConstants.setItalic(sSys, true);
        StyleConstants.setBold(sIn, true);
        styleConsole();
        console.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent e) {
                jumpFromConsole(console.viewToModel2D(e.getPoint()));
            }
        });
        console.setToolTipText("Click an error message to jump to its line");
        JScrollPane consoleScroll = new JScrollPane(console);
        consoleScroll.setBorder(BorderFactory.createEmptyBorder());

        JPanel inputRow = new JPanel(new BorderLayout(6, 0));
        inputRow.setBorder(BorderFactory.createEmptyBorder(4, 6, 4, 6));
        JLabel inLabel = new JLabel("Program input:");
        inputRow.add(inLabel, BorderLayout.WEST);
        inputRow.add(input, BorderLayout.CENTER);
        JPanel inButtons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 4, 0));
        inButtons.add(sendBtn);
        inButtons.add(eofBtn);
        inputRow.add(inButtons, BorderLayout.EAST);
        input.setFont(mono);
        input.addActionListener(e -> sendInput());
        input.setToolTipText("Type input for GET LIST and press Enter. Ctrl+D ends the input (end of file).");
        input.getInputMap().put(KeyStroke.getKeyStroke("ctrl D"), "eof");
        input.getActionMap().put("eof", action(this::sendEof));
        sendBtn.addActionListener(e -> sendInput());
        eofBtn.addActionListener(e -> sendEof());
        eofBtn.setToolTipText("Close the program's input, raising ENDFILE(SYSIN)");

        JPanel bottom = new JPanel(new BorderLayout());
        JLabel consoleTitle = new JLabel("OUTPUT");
        consoleTitle.setFont(consoleTitle.getFont().deriveFont(Font.BOLD, 11f));
        consoleTitle.setForeground(Theme.c().textDim);
        JPanel consoleHead = new JPanel(new BorderLayout()) {
            @Override
            public void updateUI() {
                super.updateUI();
                setBackground(Theme.c().header);
                setBorder(BorderFactory.createCompoundBorder(BorderFactory.createMatteBorder(1, 0, 1, 0, Theme.c().border),
                        BorderFactory.createEmptyBorder(2, 10, 2, 6)));
                consoleTitle.setForeground(Theme.c().textDim);
            }
        };
        consoleHead.updateUI();
        consoleHead.add(consoleTitle, BorderLayout.WEST);
        JPanel consoleTools = new JPanel(new FlowLayout(FlowLayout.RIGHT, 2, 0));
        consoleTools.setOpaque(false);
        consoleTools.add(FindBar.flat(Icons.get("copy", null), "Copy all the output", () -> {
            java.awt.datatransfer.StringSelection sel = new java.awt.datatransfer.StringSelection(console.getText());
            Toolkit.getDefaultToolkit().getSystemClipboard().setContents(sel, null);
            setStatus("Output copied");
        }));
        consoleTools.add(FindBar.flat(Icons.get("clear", null), "Clear the output (Ctrl+K)", () -> console.setText("")));
        consoleHead.add(consoleTools, BorderLayout.EAST);
        bottom.add(consoleHead, BorderLayout.NORTH);
        debugView = new DebugView(debugHost());
        debugView.setVisible(false);
        debugView.setWatches(List.of(prefs.get("watches", "").split("\n")));
        debugView.setPreferredSize(new Dimension(400, 200));
        debugView.setMinimumSize(new Dimension(220, 100));
        bottom.add(consoleScroll, BorderLayout.CENTER);
        installDebugHover();
        bottom.add(inputRow, BorderLayout.SOUTH);

        JSplitPane split = new JSplitPane(JSplitPane.VERTICAL_SPLIT, editorPanel, bottom);
        editorSplit = split;
        split.setResizeWeight(0.68);
        split.setDividerSize(6);
        split.setBorder(BorderFactory.createEmptyBorder());

        // ---------------------------------------------------------- toolbar
        JToolBar tb = new JToolBar() {
            @Override
            public void updateUI() {
                super.updateUI();
                setBorder(BorderFactory.createCompoundBorder(BorderFactory.createMatteBorder(0, 0, 1, 0, Theme.c().border),
                        BorderFactory.createEmptyBorder(3, 6, 3, 6)));
            }
        };
        tb.setFloatable(false);
        tb.updateUI();
        JButton newBtn = new JButton("New"), openBtn = new JButton("Open"), saveBtn = new JButton("Save");
        newBtn.addActionListener(e -> newFile());
        openBtn.addActionListener(e -> openDialog());
        saveBtn.addActionListener(e -> save(false));
        compileBtn.addActionListener(e -> compileOnly());
        runBtn.addActionListener(e -> run());
        stopBtn.addActionListener(e -> stop());
        runBtn.setToolTipText("Compile and run (F5)");
        compileBtn.setToolTipText("Compile only (F9)");
        stopBtn.setToolTipText("Stop the running program (Shift+F5)");
        JButton examplesBtn = new JButton("Examples");
        examplesBtn.addActionListener(e -> {
            // made when shown, so it has the current theme
            examplesPopup = new JPopupMenu();
            buildExamplesMenu(examplesPopup);
            examplesPopup.show(examplesBtn, 0, examplesBtn.getHeight());
        });
        newBtn.setToolTipText("New program (Ctrl+N)");
        openBtn.setToolTipText("Open a file (Ctrl+O)");
        saveBtn.setToolTipText("Save (Ctrl+S)");
        examplesBtn.setToolTipText("Open one of the example programs");
        tool(newBtn, "new", null);
        tool(openBtn, "open", null);
        tool(saveBtn, "save", null);
        tool(compileBtn, "compile", null);
        tool(runBtn, "run", new Color(0x2DA44E));
        runBtn.setText("Run");
        tool(debugBtn, "debug", new Color(0xD9822B));
        tool(stopBtn, "stop", new Color(0xE5484D));
        stopBtn.setText("Stop");
        tool(depsBtn, "deps", null);
        tool(examplesBtn, "examples", null);
        for (JButton b : new JButton[] {newBtn, openBtn, saveBtn}) tb.add(b);
        tb.addSeparator();
        tb.add(compileBtn);
        tb.add(runBtn);
        debugBtn.addActionListener(e -> debug());
        debugBtn.setToolTipText("Run in the debugger: stops at breakpoints (click the line numbers to set them) (Ctrl+F5)");
        tb.add(debugBtn);
        tb.add(stopBtn);
        depsBtn.addActionListener(e -> editDeps());
        depsBtn.setToolTipText("Source files, libraries and folders where external procedures are looked for (Ctrl+Shift+D)");
        tb.add(depsBtn);
        tb.addSeparator();
        tb.add(examplesBtn);
        tb.add(Box.createHorizontalGlue());
        JButton themeBtn = new JButton();
        tool(themeBtn, Theme.c().dark ? "sun" : "moon", null);
        themeBtn.setToolTipText("Switch between the light and the dark theme");
        themeBtn.addActionListener(e -> {
            setTheme(Theme.c().dark ? Theme.LIGHT : Theme.DARK);
            themeBtn.setIcon(Icons.get(Theme.c().dark ? "sun" : "moon", null));
        });
        tb.add(themeBtn);

        // ---------------------------------------------------------- status bar
        JPanel statusBar = new JPanel(new BorderLayout(10, 0)) {
            @Override
            public void updateUI() {
                super.updateUI();
                setBackground(Theme.c().header);
                setBorder(BorderFactory.createCompoundBorder(BorderFactory.createMatteBorder(1, 0, 0, 0, Theme.c().border),
                        BorderFactory.createEmptyBorder(3, 10, 3, 10)));
            }
        };
        statusBar.updateUI();
        runState.setFont(runState.getFont().deriveFont(Font.BOLD));
        setRunState("Ready", null);
        statusBar.add(runState, BorderLayout.WEST);
        statusBar.add(status, BorderLayout.CENTER);
        statusBar.add(caretInfo, BorderLayout.EAST);

        setJMenuBar(buildMenuBar());
        JPanel root = new JPanel(new BorderLayout());
        root.add(tb, BorderLayout.NORTH);
        project = new ProjectView(projectHost(), initialProjectDir());
        // the debugger's panel is a column on the right, beside the editor and the output
        debugSplit = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, split, debugView);
        debugSplit.setResizeWeight(1.0);
        debugSplit.setDividerSize(0);
        debugSplit.setBorder(BorderFactory.createEmptyBorder());
        projectSplit = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, project, debugSplit);
        projectSplit.setDividerSize(6);
        projectSplit.setBorder(BorderFactory.createEmptyBorder());
        projectSplit.setDividerLocation(prefs.getInt("projectWidth", 240));
        root.add(projectSplit, BorderLayout.CENTER);
        showProject(prefs.getBoolean("projectVisible", true));
        root.add(statusBar, BorderLayout.SOUTH);
        setContentPane(root);

        applyThemeColors();
        setRunning(false);
        setDefaultCloseOperation(WindowConstants.DO_NOTHING_ON_CLOSE);
        addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosing(WindowEvent e) {
                exit();
            }
        });
        setIconImages(List.of(appIcon(16), appIcon(32), appIcon(48), appIcon(64), appIcon(128)));
        setSize(prefs.getInt("width", 1000), prefs.getInt("height", 760));
        setLocationRelativeTo(null);
    }

    /** The application icon (same design as icons/pli-ide.svg), drawn at the given size. */
    static Image appIcon(int size) {
        java.awt.image.BufferedImage img = new java.awt.image.BufferedImage(size, size, java.awt.image.BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g.scale(size / 128.0, size / 128.0);
        g.setPaint(new GradientPaint(0, 6, new Color(0x3D5AFE), 0, 122, new Color(0x1A237E)));
        g.fillRoundRect(6, 6, 116, 116, 44, 44);
        g.setColor(new Color(255, 255, 255, 46));
        g.fillRoundRect(18, 20, 92, 12, 8, 8);
        g.setColor(Color.WHITE);
        g.setFont(monoFont(40).deriveFont(Font.BOLD));
        FontMetrics fm = g.getFontMetrics();
        g.drawString("PL/I", 64 - fm.stringWidth("PL/I") / 2, 78);
        g.setColor(new Color(0x69F0AE));
        g.fillPolygon(new int[] {52, 52, 70}, new int[] {92, 112, 102}, 3);
        g.dispose();
        return img;
    }

    private static Font monoFont(int size) {
        String[] candidates = {"JetBrains Mono", "DejaVu Sans Mono", "Liberation Mono", "Consolas", "Menlo"};
        java.util.Set<String> have = new java.util.HashSet<>(java.util.Arrays.asList(
                GraphicsEnvironment.getLocalGraphicsEnvironment().getAvailableFontFamilyNames()));
        for (String c : candidates) if (have.contains(c)) return new Font(c, Font.PLAIN, size);
        return new Font(Font.MONOSPACED, Font.PLAIN, size);
    }

    private static Action action(Runnable r) {
        return new AbstractAction() {
            @Override
            public void actionPerformed(ActionEvent e) {
                r.run();
            }
        };
    }

    // ================================================================ menus

    private JMenuItem item(String name, String key, Runnable r) {
        JMenuItem i = new JMenuItem(name);
        if (key != null) i.setAccelerator(KeyStroke.getKeyStroke(key));
        i.addActionListener(e -> r.run());
        return i;
    }

    private JMenuBar buildMenuBar() {
        JMenuBar mb = new JMenuBar();
        mb.getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW).put(KeyStroke.getKeyStroke("F10"), "none");
        JMenu file = new JMenu("File");
        file.add(item("New", "ctrl N", this::newFile));
        file.add(item("Open...", "ctrl O", this::openDialog));
        JMenu recent = new JMenu("Open Recent");
        recent.addMenuListener(new javax.swing.event.MenuListener() {
            public void menuSelected(javax.swing.event.MenuEvent e) { buildRecentMenu(recent); }
            public void menuDeselected(javax.swing.event.MenuEvent e) {}
            public void menuCanceled(javax.swing.event.MenuEvent e) {}
        });
        file.add(recent);
        file.addSeparator();
        file.add(item("Save", "ctrl S", () -> save(false)));
        file.add(item("Save As...", "ctrl shift S", () -> save(true)));
        file.add(item("Save All", "ctrl alt S", this::saveAll));
        file.add(item("Close Tab", "ctrl W", () -> closeTab(tab)));
        file.addSeparator();
        file.add(item("Open Folder as Project...", null, this::chooseProjectFolder));
        file.addSeparator();
        file.add(item("Export Runnable Jar...", "ctrl E", this::exportJar));
        file.addSeparator();
        file.add(item("Exit", "ctrl Q", this::exit));
        mb.add(file);

        JMenu edit = new JMenu("Edit");
        edit.add(item("Undo", "ctrl Z", this::doUndo));
        edit.add(item("Redo", "ctrl Y", this::doRedo));
        edit.addSeparator();
        edit.add(item("Cut", "ctrl X", editor::cut));
        edit.add(item("Copy", "ctrl C", editor::copy));
        edit.add(item("Paste", "ctrl V", editor::paste));
        edit.add(item("Select All", "ctrl A", editor::selectAll));
        edit.addSeparator();
        edit.add(item("Find...", "ctrl F", () -> findBar.open(false)));
        edit.add(item("Replace...", "ctrl H", () -> findBar.open(true)));
        edit.add(item("Find Next", "F3", () -> findBar.next(1)));
        edit.add(item("Find Previous", "shift F3", () -> findBar.next(-1)));
        edit.add(item("Go to Line...", "ctrl L", this::gotoLineDialog));
        edit.addSeparator();
        edit.add(item("Complete Code", "ctrl SPACE", () -> completion.complete()));
        JCheckBoxMenuItem autoItem = new JCheckBoxMenuItem("Suggest While Typing", prefs.getBoolean("autoComplete", true));
        autoItem.addActionListener(e -> {
            prefs.putBoolean("autoComplete", autoItem.isSelected());
            completion.setAuto(autoItem.isSelected());
        });
        edit.add(autoItem);
        edit.addSeparator();
        edit.add(item("Comment / Uncomment Lines", "ctrl SLASH", this::toggleComment));
        mb.add(edit);

        JMenu runMenu = new JMenu("Run");
        runMenu.add(item("Run", "F5", this::run));
        runMenu.add(item("Compile", "F9", this::compileOnly));
        runMenu.add(item("Stop", "shift F5", this::stop));
        runMenu.addSeparator();
        runMenu.add(item("Debug", "ctrl F5", this::debug));
        runMenu.add(item("Toggle Breakpoint", "ctrl F8", () -> toggleBreakpoint(caretLine())));
        runMenu.add(item("Edit Breakpoint Condition...", "ctrl shift F8", () -> editBreakpoint(caretLine(), false)));
        runMenu.add(item("Add Logpoint...", "ctrl alt F8", () -> editBreakpoint(caretLine(), true)));
        runMenu.add(item("Stop on Conditions...", null, this::conditionBreakpointsDialog));
        runMenu.add(item("Clear All Breakpoints", null, this::clearBreakpoints));
        runMenu.add(item("Continue", "F8", () -> { if (debugPaused) dbg.resume(); }));
        runMenu.add(item("Step Over", "F10", () -> { if (debugPaused) dbg.stepOver(); }));
        runMenu.add(item("Step Into", "F11", () -> { if (debugPaused) dbg.stepInto(); }));
        runMenu.add(item("Step Out", "shift F11", () -> { if (debugPaused) dbg.stepOut(); }));
        runMenu.add(item("Run to Cursor", "ctrl F10", () -> { if (debugPaused) dbg.runTo(displayName, caretLine()); }));
        runMenu.add(item("Pause", null, () -> { if (dbg != null && !debugPaused) dbg.pause(); }));
        runMenu.add(item("Add Watch...", "ctrl shift W", this::addWatchDialog));
        runMenu.addSeparator();
        runMenu.add(item("Dependencies...", "ctrl shift D", this::editDeps));
        JCheckBoxMenuItem mainframeItem = new JCheckBoxMenuItem("Mainframe Data (EBCDIC, IBM Mapping)", prefs.getBoolean("mainframe", false));
        mainframeItem.setToolTipText("<html>Compile as <code>plic --mainframe</code>: characters in EBCDIC, FLOAT in hexadecimal"
                + " floating point,<br>and structures mapped by IBM's rules, so records from z/OS can be read as they are</html>");
        Compiler.mainframe = mainframeItem.isSelected();
        mainframeItem.addActionListener(e -> {
            prefs.putBoolean("mainframe", mainframeItem.isSelected());
            Compiler.mainframe = mainframeItem.isSelected();
        });
        runMenu.add(mainframeItem);
        runMenu.addSeparator();
        runMenu.add(item("Clear Output", "ctrl K", () -> console.setText("")));
        mb.add(runMenu);

        JMenu view = new JMenu("View");
        projectToggle.setAccelerator(KeyStroke.getKeyStroke("alt 1"));
        projectToggle.addActionListener(e -> showProject(projectToggle.isSelected()));
        view.add(projectToggle);
        view.add(item("Reveal Current File in Project", null, () -> {
            showProject(true);
            if (currentFile != null) project.reveal(currentFile);
        }));
        view.add(item("Choose Project Folder...", "ctrl shift O", this::chooseProjectFolder));
        view.addSeparator();
        JMenu theme = new JMenu("Theme");
        ButtonGroup themes = new ButtonGroup();
        for (Theme t : new Theme[] {Theme.LIGHT, Theme.DARK}) {
            JRadioButtonMenuItem r = new JRadioButtonMenuItem(t.name, Theme.c() == t);
            r.addActionListener(e -> setTheme(t));
            themes.add(r);
            theme.add(r);
        }
        theme.addMenuListener(new javax.swing.event.MenuListener() {
            public void menuSelected(javax.swing.event.MenuEvent e) {
                for (Component c : theme.getMenuComponents())
                    if (c instanceof JRadioButtonMenuItem) ((JRadioButtonMenuItem) c).setSelected(((JRadioButtonMenuItem) c).getText().equals(Theme.c().name));
            }
            public void menuDeselected(javax.swing.event.MenuEvent e) {}
            public void menuCanceled(javax.swing.event.MenuEvent e) {}
        });
        view.add(theme);
        view.add(item("Zoom In", "ctrl EQUALS", () -> zoom(1)));
        view.add(item("Zoom Out", "ctrl MINUS", () -> zoom(-1)));
        view.add(item("Reset Zoom", "ctrl 0", () -> zoom(0)));
        view.addSeparator();
        view.add(item("Next Tab", "ctrl PAGE_DOWN", () -> cycleTab(1)));
        view.add(item("Previous Tab", "ctrl PAGE_UP", () -> cycleTab(-1)));
        mb.add(view);
        // Ctrl+Tab too, and Ctrl+Plus on keypads
        JRootPane rp = getRootPane();
        rp.getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW).put(KeyStroke.getKeyStroke("ctrl TAB"), "nextTab");
        rp.getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW).put(KeyStroke.getKeyStroke("ctrl shift TAB"), "prevTab");
        rp.getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW).put(KeyStroke.getKeyStroke("ctrl ADD"), "zoomIn");
        rp.getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW).put(KeyStroke.getKeyStroke("ctrl shift EQUALS"), "zoomIn");
        rp.getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW).put(KeyStroke.getKeyStroke("ctrl SUBTRACT"), "zoomOut");
        rp.getActionMap().put("nextTab", action(() -> cycleTab(1)));
        rp.getActionMap().put("prevTab", action(() -> cycleTab(-1)));
        rp.getActionMap().put("zoomIn", action(() -> zoom(1)));
        rp.getActionMap().put("zoomOut", action(() -> zoom(-1)));

        JMenu ex = new JMenu("Examples");
        buildExamplesMenu(ex.getPopupMenu());
        mb.add(ex);

        JMenu help = new JMenu("Help");
        help.add(item("Language Quick Reference", "F1", this::showReference));
        help.add(item("Built-in Functions", "shift F1", this::showBuiltins));
        help.add(item("About", null, () -> JOptionPane.showMessageDialog(this,
                "PL/I IDE\n\nA small development environment for the plic PL/I compiler.\n"
                        + "Programs are compiled to JVM bytecode and run as a separate process.",
                "About", JOptionPane.INFORMATION_MESSAGE)));
        mb.add(help);
        return mb;
    }

    // ============================================================= examples

    private static final class Example {
        String file, category, title;
    }

    private static List<Example> examples() {
        List<Example> l = new ArrayList<>();
        try (InputStream in = Ide.class.getResourceAsStream("examples/index.txt")) {
            if (in == null) return l;
            BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
            String line;
            while ((line = r.readLine()) != null) {
                if (line.isBlank() || line.startsWith("#")) continue;
                String[] p = line.split("\\|");
                Example e = new Example();
                e.file = p[0].trim();
                e.category = p[1].trim();
                e.title = p[2].trim();
                l.add(e);
            }
        } catch (IOException ignored) {
            // no examples
        }
        return l;
    }

    private void buildExamplesMenu(JPopupMenu menu) {
        Map<String, JMenu> cats = new LinkedHashMap<>();
        for (Example e : examples()) {
            JMenu m = cats.computeIfAbsent(e.category, JMenu::new);
            m.add(item(e.title, null, () -> loadExample(e.file, e.title)));
        }
        for (JMenu m : cats.values()) menu.add(m);
    }

    private void loadExample(String file, String title) {
        try (InputStream in = Ide.class.getResourceAsStream("examples/" + file)) {
            if (in == null) throw new IOException("example " + file + " not found");
            String text = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            stash();
            for (Tab t : tabs) {
                if (t.file == null && t.name.equals(file) && !t.modified) {
                    select(t);
                    return;
                }
            }
            tabForNew(file);
            setText(text);
            currentFile = null;
            displayName = file;
            loadBreakpoints();
            setDeps(List.of(), List.of(), false);
            setModified(false);
            setStatus("Loaded example: " + title + "  (press F5 to run it)");
        } catch (IOException e) {
            error("Cannot load example: " + e.getMessage());
        }
    }

    // ============================================================== editing

    private void installEditorKeys() {
        InputMap im = editor.getInputMap();
        ActionMap am = editor.getActionMap();
        im.put(KeyStroke.getKeyStroke("TAB"), "pli-tab");
        am.put("pli-tab", action(() -> editor.replaceSelection("   ")));
        im.put(KeyStroke.getKeyStroke("ENTER"), "pli-newline");
        am.put("pli-newline", action(() -> {
            try {
                int pos = editor.getCaretPosition();
                Element line = doc.getDefaultRootElement().getElement(doc.getDefaultRootElement().getElementIndex(pos));
                String text = doc.getText(line.getStartOffset(), pos - line.getStartOffset());
                int k = 0;
                while (k < text.length() && (text.charAt(k) == ' ' || text.charAt(k) == '\t')) k++;
                String indent = text.substring(0, k);
                String trimmed = text.trim().toUpperCase();
                if (trimmed.endsWith("DO;") || trimmed.endsWith("BEGIN;") || trimmed.matches(".*\\bPROC(EDURE)?\\b.*;")
                        || trimmed.matches("SELECT\\b.*;") || trimmed.matches(".*:\\s*DO\\b.*;") || trimmed.matches("DO\\b.*;"))
                    indent += "   ";
                editor.replaceSelection("\n" + indent);
            } catch (BadLocationException e) {
                editor.replaceSelection("\n");
            }
        }));
        im.put(KeyStroke.getKeyStroke("shift TAB"), "pli-outdent");
        am.put("pli-outdent", action(() -> {
            try {
                Element root = doc.getDefaultRootElement();
                Element line = root.getElement(root.getElementIndex(editor.getCaretPosition()));
                int s = line.getStartOffset();
                int n = 0;
                while (n < 3 && " ".equals(doc.getText(s + n, 1))) n++;
                if (n > 0) doc.remove(s, n);
            } catch (BadLocationException ignored) {
                // nothing to outdent
            }
        }));
    }

    private void edited() {
        if (highlighting) return;
        setModified(true);
        clearErrorMark();
        highlightTimer.restart();
    }

    private void rehighlight() {
        if (project != null && project.isVisible()) project.textChanged();
        highlighting = true;
        try {
            highlighter.highlight(doc, editor.getText().replace("\r", ""));
            if (tab != null) tab.styled = Theme.c();
        } finally {
            highlighting = false;
        }
    }

    private void setText(String text) {
        highlighting = true;
        try {
            editor.setText(text.replace("\r\n", "\n"));
        } finally {
            highlighting = false;
        }
        rehighlight();
        undo.discardAllEdits();
        editor.setCaretPosition(0);
        clearErrorMark();
    }

    private void doUndo() {
        try {
            if (undo.canUndo()) undo.undo();
        } catch (CannotUndoException ignored) {
            // nothing
        }
    }

    private void doRedo() {
        try {
            if (undo.canRedo()) undo.redo();
        } catch (CannotRedoException ignored) {
            // nothing
        }
    }

    private void toggleComment() {
        try {
            Element root = doc.getDefaultRootElement();
            int a = root.getElementIndex(editor.getSelectionStart());
            int b = root.getElementIndex(Math.max(editor.getSelectionStart(), editor.getSelectionEnd() - 1));
            boolean allCommented = true;
            for (int i = a; i <= b; i++) {
                String t = lineText(i).trim();
                if (!t.isEmpty() && !(t.startsWith("/*") && t.endsWith("*/"))) allCommented = false;
            }
            for (int i = b; i >= a; i--) {
                Element e = root.getElement(i);
                String t = lineText(i);
                if (t.trim().isEmpty()) continue;
                String nt;
                if (allCommented) {
                    nt = t.replaceFirst("/\\* ?", "").replaceFirst(" ?\\*/\\s*$", "");
                } else {
                    nt = "/* " + t + " */";
                }
                doc.remove(e.getStartOffset(), t.length());
                doc.insertString(e.getStartOffset(), nt, null);
            }
        } catch (BadLocationException ignored) {
            // ignore
        }
    }

    private String lineText(int i) throws BadLocationException {
        Element e = doc.getDefaultRootElement().getElement(i);
        int end = Math.min(e.getEndOffset(), doc.getLength());
        String t = doc.getText(e.getStartOffset(), end - e.getStartOffset());
        return t.endsWith("\n") ? t.substring(0, t.length() - 1) : t;
    }

    private void updateCaretInfo() {
        int pos = editor.getCaretPosition();
        Element root = doc.getDefaultRootElement();
        int line = root.getElementIndex(pos);
        int col = pos - root.getElement(line).getStartOffset();
        caretInfo.setText("Ln " + (line + 1) + ", Col " + (col + 1));
    }

    private void gotoLineDialog() {
        String s = JOptionPane.showInputDialog(this, "Line number:", "Go to Line", JOptionPane.PLAIN_MESSAGE);
        if (s == null) return;
        try {
            gotoLine(Integer.parseInt(s.trim()), false);
        } catch (NumberFormatException ignored) {
            // ignore
        }
    }

    private void gotoLine(int line, boolean mark) {
        Element root = doc.getDefaultRootElement();
        if (line < 1 || line > root.getElementCount()) return;
        Element e = root.getElement(line - 1);
        editor.setCaretPosition(e.getStartOffset());
        try {
            Rectangle2D r = editor.modelToView2D(e.getStartOffset());
            if (r != null) {
                Rectangle rr = r.getBounds();
                rr.height += 80;
                rr.y = Math.max(0, rr.y - 40);
                editor.scrollRectToVisible(rr);
            }
        } catch (BadLocationException ignored) {
            // ignore
        }
        if (mark) markErrorLine(line);
        editor.requestFocusInWindow();
    }

    private void markErrorLine(int line) {
        clearErrorMark();
        Element e = doc.getDefaultRootElement().getElement(line - 1);
        try {
            errorHighlight = editor.getHighlighter().addHighlight(e.getStartOffset(), e.getEndOffset(),
                    new LinePainter(Theme.c().errorLine));
        } catch (BadLocationException ignored) {
            // ignore
        }
        gutter.setErrorLine(line);
    }

    private void clearErrorMark() {
        if (errorHighlight != null) {
            editor.getHighlighter().removeHighlight(errorHighlight);
            errorHighlight = null;
        }
        gutter.setErrorLine(0);
    }

    /** Paints the full width of a line. */
    private static final class LinePainter implements Highlighter.HighlightPainter {
        private final Color color;

        LinePainter(Color c) {
            color = c;
        }

        @Override
        public void paint(Graphics g, int p0, int p1, Shape bounds, JTextComponent c) {
            try {
                Rectangle2D r = c.modelToView2D(p0);
                if (r == null) return;
                g.setColor(color);
                g.fillRect(0, (int) r.getY(), c.getWidth(), (int) r.getHeight());
            } catch (BadLocationException ignored) {
                // ignore
            }
        }
    }

    // ================================================================ tabs

    private Tab newTab(String name) {
        Tab t = new Tab();
        t.name = name;
        t.doc = new DefaultStyledDocument();
        t.doc.addDocumentListener(new DocumentListener() {
            public void insertUpdate(DocumentEvent e) { if (t == tab) edited(); }
            public void removeUpdate(DocumentEvent e) { if (t == tab) edited(); }
            public void changedUpdate(DocumentEvent e) {}
        });
        t.doc.addUndoableEditListener(e -> {
            if (!highlighting) t.undo.addEdit(e.getEdit());
        });
        return t;
    }

    /** the shown tab's state, kept in its Tab (the fields hold it while it is shown) */
    private void stash() {
        if (tab == null) return;
        tab.file = currentFile;
        tab.name = displayName;
        tab.modified = modified;
        tab.depsChanged = depsChanged;
        tab.caret = editor.getCaretPosition();
        if (editorScroll != null) tab.view = editorScroll.getViewport().getViewPosition();
    }

    /** show tab t in the editor */
    private void showTab(Tab t) {
        if (completion != null) completion.hide();
        if (editorScroll != null) clearErrorMark();
        if (editorScroll != null) clearExecLine();
        tab = t;
        currentFile = t.file;
        displayName = t.name;
        modified = t.modified;
        doc = t.doc;
        undo = t.undo;
        deps = t.deps;
        javaPath = t.javaPath;
        depsChanged = t.depsChanged;
        breakpoints = t.bps;
        bpConditions = t.conds;
        highlighting = true;
        try {
            editor.setDocument(doc);
        } finally {
            highlighting = false;
        }
        if (t.styled != Theme.c()) rehighlight();
        editor.setCaretPosition(Math.min(t.caret, doc.getLength()));
        if (editorScroll == null) return;
        Point v = t.view;
        SwingUtilities.invokeLater(() -> editorScroll.getViewport().setViewPosition(v));
        setModified(modified);
        updateDepsButton();
        gutter.repaint();
        updateCaretInfo();
        if (project != null) project.currentChanged(false);
        // stopped in the debugger in this file: show where
        if (debugPaused && debugView.selectedFrame() != null && debugView.selectedFrame().file.equals(displayName)) showExecLine(debugView.selectedFrame());
        if (tabStrip != null) {
            tabStrip.reveal();
            tabStrip.repaint();
        }
        editor.setEditable(dbg == null);
    }

    private void select(Tab t) {
        if (t == tab) return;
        stash();
        showTab(t);
        saveSession();
    }

    private Tab tabFor(File f) {
        if (f == null) return null;
        File a = f.getAbsoluteFile();
        stash();
        for (Tab t : tabs) if (t.file != null && t.file.getAbsoluteFile().equals(a)) return t;
        return null;
    }

    /** a tab for new contents: the shown one if it is an unchanged scratch tab (an example, a new program), or a new one */
    private Tab tabForNew(String name) {
        stash();
        if (tab != null && tab.file == null && !tab.modified && breakpoints.isEmpty()) {
            tab.name = name;
            displayName = name;
            return tab;
        }
        Tab t = newTab(name);
        tabs.add(tabs.indexOf(tab) + 1, t);
        select(t);
        return t;
    }

    /** close tab t (asking to save it first); returns false if cancelled */
    private boolean closeTab(Tab t) {
        select(t);
        if (!confirmDiscard()) return false;
        saveBreakpoints();
        int i = tabs.indexOf(t);
        tabs.remove(t);
        if (tabs.isEmpty()) {
            Tab n = newTab("untitled.pli");
            tabs.add(n);
            tab = null;
            showTab(n);
            setText("");
            setModified(false);
        } else {
            tab = null;
            showTab(tabs.get(Math.min(i, tabs.size() - 1)));
        }
        if (dbg != null) dbg.setBreakpoints(t.name, Map.of());
        saveSession();
        return true;
    }

    private void cycleTab(int dir) {
        if (tabs.size() < 2) return;
        int i = (tabs.indexOf(tab) + dir + tabs.size()) % tabs.size();
        select(tabs.get(i));
        editor.requestFocusInWindow();
    }

    private TabStrip.Host tabHost() {
        return new TabStrip.Host() {
            public int count() { return tabs.size(); }

            public String title(int i) { return tabs.get(i) == tab ? displayName : tabs.get(i).name; }

            public String tooltip(int i) {
                Tab t = tabs.get(i);
                File f = t == tab ? currentFile : t.file;
                return f != null ? f.getAbsolutePath() : title(i) + " (not saved)";
            }

            public boolean modified(int i) { return tabs.get(i) == tab ? modified : tabs.get(i).modified; }

            public int selected() { return tabs.indexOf(tab); }

            public void select(int i) {
                Ide.this.select(tabs.get(i));
                editor.requestFocusInWindow();
            }

            public void close(int i) { closeTab(tabs.get(i)); }

            public void menu(int i, MouseEvent e) {
                Tab t = tabs.get(i);
                JPopupMenu m = new JPopupMenu();
                m.add(menuItem("Close", () -> closeTab(t)));
                m.add(menuItem("Close Others", () -> {
                    for (Tab o : new ArrayList<>(tabs)) if (o != t && !closeTab(o)) return;
                }));
                m.add(menuItem("Close All", () -> {
                    for (Tab o : new ArrayList<>(tabs)) if (!closeTab(o)) return;
                }));
                m.addSeparator();
                File f = t == tab ? currentFile : t.file;
                JMenuItem reveal = menuItem("Reveal in Project", () -> {
                    showProject(true);
                    project.reveal(f);
                });
                reveal.setEnabled(f != null);
                m.add(reveal);
                JMenuItem copy = menuItem("Copy Path", () -> Toolkit.getDefaultToolkit().getSystemClipboard()
                        .setContents(new java.awt.datatransfer.StringSelection(f.getAbsolutePath()), null));
                copy.setEnabled(f != null);
                m.add(copy);
                m.show(e.getComponent(), e.getX(), e.getY());
            }
        };
    }

    /** the open saved files are reopened next time */
    private void saveSession() {
        if (tabStrip == null) return;
        stash();
        StringBuilder sb = new StringBuilder();
        for (Tab t : tabs) if (t.file != null) sb.append(t.file.getAbsolutePath()).append('\n');
        if (sb.length() < Preferences.MAX_VALUE_LENGTH) prefs.put("openTabs", sb.toString());
        prefs.put("activeTab", tab != null && tab.file != null ? tab.file.getAbsolutePath() : "");
    }

    private boolean restoreSession() {
        String active = prefs.get("activeTab", "");
        boolean any = false;
        for (String path : prefs.get("openTabs", "").split("\n")) {
            File f = new File(path);
            if (path.isBlank() || !f.isFile()) continue;
            openFile(f);
            any = true;
        }
        if (!active.isEmpty()) {
            Tab t = tabFor(new File(active));
            if (t != null) select(t);
        }
        return any;
    }

    private void addRecent(File f) {
        List<String> l = new ArrayList<>(List.of(prefs.get("recent", "").split("\n")));
        l.removeIf(x -> x.isBlank() || x.equals(f.getAbsolutePath()));
        l.add(0, f.getAbsolutePath());
        while (l.size() > 12) l.remove(l.size() - 1);
        prefs.put("recent", String.join("\n", l));
    }

    private void buildRecentMenu(JMenu m) {
        m.removeAll();
        for (String path : prefs.get("recent", "").split("\n")) {
            if (path.isBlank()) continue;
            File f = new File(path);
            JMenuItem i = menuItem(f.getName() + "   —   " + f.getParent(), () -> {
                if (f.isFile()) openFile(f);
                else setStatus(path + " no longer exists");
            });
            i.setEnabled(f.isFile());
            m.add(i);
        }
        if (m.getItemCount() == 0) {
            JMenuItem none = new JMenuItem("(no recent files)");
            none.setEnabled(false);
            m.add(none);
        } else {
            m.addSeparator();
            m.add(menuItem("Clear Recent Files", () -> prefs.remove("recent")));
        }
    }

    // ================================================================ look

    private void setTheme(Theme t) {
        Theme.install(t);
        prefs.put("theme", t.name);
        SwingUtilities.updateComponentTreeUI(this);
        for (Window w : Window.getWindows()) if (w != this && w.isDisplayable()) SwingUtilities.updateComponentTreeUI(w);
        applyThemeColors();
        // the shown tab now, the others when they are shown
        rehighlight();
        // the new look's highlighter lost the marks: the line stopped at, the error line, the matches
        errorHighlight = null;
        execHighlight = null;
        gutter.setErrorLine(0);
        if (debugPaused && debugView.selectedFrame() != null) showExecLine(debugView.selectedFrame());
        findBar.refreshMarks();
        repaint();
    }

    /** the colours the IDE sets itself (not from the look and feel) */
    private void applyThemeColors() {
        Theme t = Theme.c();
        editor.setBackground(t.editorBg);
        editor.setForeground(t.editorFg);
        editor.setCaretColor(t.caret);
        editor.setSelectionColor(t.editorSel);
        editor.setSelectedTextColor(null);
        editorScroll.getViewport().setBackground(t.editorBg);
        console.setBackground(t.consoleBg);
        console.setCaretColor(t.caret);
        console.setSelectionColor(t.editorSel);
        styleConsole();
        if (findBar != null) SwingUtilities.updateComponentTreeUI(findBar);
    }

    /** the output's styles in the theme's colours; text already shown is recoloured */
    private void styleConsole() {
        Theme t = Theme.c();
        Map<Object, Color[]> before = new java.util.HashMap<>();
        for (SimpleAttributeSet a : new SimpleAttributeSet[] {sOut, sErr, sSys, sIn, sWarn, sOk, sLog})
            before.put(a, new Color[] {StyleConstants.getForeground(a), (Color) a.getAttribute(StyleConstants.Background)});
        StyleConstants.setForeground(sOut, t.out);
        StyleConstants.setForeground(sErr, t.err);
        StyleConstants.setForeground(sLog, t.logFg);
        StyleConstants.setBackground(sLog, t.logBg);
        StyleConstants.setForeground(sSys, t.sys);
        StyleConstants.setForeground(sIn, t.in);
        StyleConstants.setForeground(sWarn, t.warn);
        StyleConstants.setForeground(sOk, t.ok);
        // recolour what is there: each run of text whose colour was a style's takes the style's new colour
        Map<Color, SimpleAttributeSet> byOld = new java.util.HashMap<>();
        for (Map.Entry<Object, Color[]> e : before.entrySet()) byOld.putIfAbsent(e.getValue()[0], (SimpleAttributeSet) e.getKey());
        for (int i = 0; i < cdoc.getLength(); ) {
            Element el = cdoc.getCharacterElement(i);
            Color fg = StyleConstants.getForeground(el.getAttributes());
            SimpleAttributeSet st = byOld.get(fg);
            int end = el.getEndOffset();
            if (st != null) {
                SimpleAttributeSet ns = new SimpleAttributeSet();
                ns.addAttribute(StyleConstants.Foreground, StyleConstants.getForeground(st));
                if (st == sLog) ns.addAttribute(StyleConstants.Background, t.logBg);
                cdoc.setCharacterAttributes(el.getStartOffset(), end - el.getStartOffset(), ns, false);
            }
            i = Math.max(end, i + 1);
        }
    }

    /** make the editor's text bigger (dir 1), smaller (-1) or the usual size (0) */
    private void zoom(int dir) {
        fontSize = dir == 0 ? 14 : Math.max(8, Math.min(40, fontSize + dir));
        prefs.putInt("fontSize", fontSize);
        Font f = monoFont(fontSize);
        editor.setFont(f);
        gutter.setFont(f);
        gutter.revalidate();
        console.setFont(monoFont(Math.max(8, fontSize - 1)));
        input.setFont(f);
        setStatus("Font size " + fontSize + "   (Ctrl+0 resets it)");
    }

    /** the bracket at (or just before) the caret and its partner */
    private void matchBrackets() {
        bracketA = bracketB = -1;
        int pos = editor.getCaretPosition();
        String text;
        try {
            text = doc.getText(0, doc.getLength());
        } catch (BadLocationException e) {
            return;
        }
        int at = -1;
        if (pos < text.length() && "()".indexOf(text.charAt(pos)) >= 0) at = pos;
        else if (pos > 0 && "()".indexOf(text.charAt(pos - 1)) >= 0) at = pos - 1;
        if (at < 0 || text.length() > 500_000) return;
        // which characters are code (not in a string or a comment)
        boolean[] code = new boolean[text.length()];
        char q = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (q == '*') {
                if (c == '*' && i + 1 < text.length() && text.charAt(i + 1) == '/') {
                    q = 0;
                    i++;
                }
            } else if (q != 0) {
                if (c == q) q = 0;
            } else if (c == '/' && i + 1 < text.length() && text.charAt(i + 1) == '*') {
                q = '*';
                i++;
            } else if (c == '\'' || c == '"') {
                q = c;
            } else {
                code[i] = true;
            }
        }
        if (!code[at]) return;
        int dir = text.charAt(at) == '(' ? 1 : -1, depth = 0;
        for (int i = at; i >= 0 && i < text.length(); i += dir) {
            if (!code[i]) continue;
            char c = text.charAt(i);
            if (c == '(') depth += dir;
            else if (c == ')') depth -= dir;
            if (depth == 0) {
                bracketA = at;
                bracketB = i;
                return;
            }
        }
        // no partner: show the lone bracket
        bracketA = at;
    }

    /** a toolbar button: an icon and a word, flat until the mouse is over it */
    private static void tool(JButton b, String icon, Color iconColor) {
        b.setIcon(Icons.get(icon, iconColor));
        b.setFocusable(false);
        b.setIconTextGap(5);
        b.setMargin(new Insets(3, 6, 3, 8));
        b.setBorder(BorderFactory.createEmptyBorder(5, 7, 5, 9));
        b.setContentAreaFilled(false);
        b.setRolloverEnabled(true);
        b.addChangeListener(e -> {
            ButtonModel m = b.getModel();
            b.setContentAreaFilled(m.isEnabled() && (m.isRollover() || m.isPressed()));
            b.setBackground(m.isPressed() ? Theme.c().pressed : Theme.c().hover);
        });
    }

    // ================================================================ files

    private void setModified(boolean m) {
        modified = m;
        if (tab != null) {
            tab.modified = m;
            tab.name = displayName;
            tab.file = currentFile;
        }
        setTitle((m ? "• " : "") + displayName + (currentFile != null ? " — " + currentFile.getAbsoluteFile().getParent() : "") + " — " + TITLE);
        if (tabStrip != null) tabStrip.repaint();
    }

    private boolean confirmDiscard() {
        if (!modified) return true;
        int r = JOptionPane.showConfirmDialog(this, "Save changes to " + displayName + "?", TITLE,
                JOptionPane.YES_NO_CANCEL_OPTION, JOptionPane.WARNING_MESSAGE);
        if (r == JOptionPane.CANCEL_OPTION || r == JOptionPane.CLOSED_OPTION) return false;
        if (r == JOptionPane.YES_OPTION) return save(false);
        return true;
    }

    private void newFile() {
        stash();
        String name = "untitled.pli";
        for (int n = 2; ; n++) {
            String nm = name;
            if (tabs.stream().noneMatch(t -> t.name.equals(nm))) break;
            name = "untitled-" + n + ".pli";
        }
        Tab t = newTab(name);
        tabs.add(tabs.indexOf(tab) + 1, t);
        select(t);
        setText("NEWPROG: PROCEDURE OPTIONS(MAIN);\n\n   PUT LIST('Hello');\n\nEND NEWPROG;\n");
        currentFile = null;
        displayName = name;
        loadBreakpoints();
        setDeps(List.of(), List.of(), false);
        setModified(false);
        editor.setCaretPosition(editor.getText().indexOf("PUT"));
        editor.requestFocusInWindow();
        setStatus("New program");
    }

    private JFileChooser chooser() {
        JFileChooser fc = new JFileChooser(prefs.get("dir", System.getProperty("user.home")));
        fc.setFileFilter(new FileNameExtensionFilter("PL/I source (*.pli, *.pl1)", "pli", "pl1", "PLI"));
        return fc;
    }

    private void openDialog() {
        JFileChooser fc = chooser();
        fc.setMultiSelectionEnabled(true);
        if (fc.showOpenDialog(this) != JFileChooser.APPROVE_OPTION) return;
        for (File f : fc.getSelectedFiles()) openFile(f);
    }

    /** open f in a tab (its own tab, if it is open already) */
    private void openFile(File f) {
        Tab open = tabFor(f);
        if (open != null) {
            select(open);
            return;
        }
        tabForNew(f.getName());
        try {
            setText(Files.readString(f.toPath(), StandardCharsets.UTF_8));
        } catch (IOException e) {
            try {
                setText(new String(Files.readAllBytes(f.toPath()), StandardCharsets.ISO_8859_1));
            } catch (IOException e2) {
                error("Cannot open " + f + ": " + e2.getMessage());
                return;
            }
        }
        currentFile = f;
        displayName = f.getName();
        prefs.put("dir", f.getAbsoluteFile().getParent());
        setModified(false);
        try {
            setDeps(Deps.read(f.toPath()), Deps.readClassPath(f.toPath()), false);
        } catch (IOException e) {
            setDeps(List.of(), List.of(), false);
            sys("Cannot read " + Deps.fileFor(f.toPath()).getFileName() + ": " + e.getMessage() + "\n", sWarn);
        }
        loadBreakpoints();
        addRecent(f);
        saveSession();
        if (dbg != null) dbg.setBreakpoints(displayName, breakpointSpecs());
        if (project != null) project.currentChanged(!openingFromProject);
        int nd = deps.size() + javaPath.size();
        setStatus("Opened " + f + (nd == 0 ? "" : "  (" + nd + " dependenc" + (nd == 1 ? "y" : "ies") + ")"));
    }

    private boolean save(boolean as) {
        File f = currentFile;
        if (f == null || as) {
            JFileChooser fc = chooser();
            fc.setSelectedFile(new File(displayName));
            if (fc.showSaveDialog(this) != JFileChooser.APPROVE_OPTION) return false;
            f = fc.getSelectedFile();
            if (!f.getName().contains(".")) f = new File(f.getPath() + ".pli");
            if (f.exists() && !f.equals(currentFile)) {
                int r = JOptionPane.showConfirmDialog(this, f.getName() + " already exists. Replace it?", TITLE,
                        JOptionPane.YES_NO_OPTION);
                if (r != JOptionPane.YES_OPTION) return false;
            }
        }
        try {
            Files.writeString(f.toPath(), editor.getText().replace("\r", ""), StandardCharsets.UTF_8);
        } catch (IOException e) {
            error("Cannot save: " + e.getMessage());
            return false;
        }
        boolean moved = !f.equals(currentFile);
        currentFile = f;
        displayName = f.getName();
        prefs.put("dir", f.getAbsoluteFile().getParent());
        setModified(false);
        if (depsChanged || moved && !(deps.isEmpty() && javaPath.isEmpty())) writeDeps();
        if (project != null) project.currentChanged(true);
        saveBreakpoints();
        addRecent(f);
        saveSession();
        setStatus("Saved " + f);
        return true;
    }

    private void saveAll() {
        stash();
        Tab here = tab;
        for (Tab t : new ArrayList<>(tabs)) {
            if (!t.modified) continue;
            select(t);
            if (!save(false)) break;
        }
        if (tabs.contains(here)) select(here);
    }

    private void exportJar() {
        Compiler.Result r = compile(true);
        if (r == null) return;
        JFileChooser fc = new JFileChooser(prefs.get("dir", System.getProperty("user.home")));
        String base = displayName.contains(".") ? displayName.substring(0, displayName.lastIndexOf('.')) : displayName;
        fc.setSelectedFile(new File(base + ".jar"));
        if (fc.showSaveDialog(this) != JFileChooser.APPROVE_OPTION) return;
        try {
            Compiler.writeJar(r, fc.getSelectedFile().toPath());
            sys("Wrote " + fc.getSelectedFile() + "   (run it with: java -jar " + fc.getSelectedFile().getName() + ")\n", sOk);
        } catch (IOException e) {
            error("Cannot write jar: " + e.getMessage());
        }
    }

    private void exit() {
        saveSession();
        stash();
        for (Tab t : new ArrayList<>(tabs)) {
            if (!t.modified) continue;
            select(t);
            if (!confirmDiscard()) return;
        }
        saveSession();
        stop();
        prefs.putInt("width", getWidth());
        if (project.isVisible()) prefs.putInt("projectWidth", projectSplit.getDividerLocation());
        if (project.root() != null) prefs.put("projectDir", project.root().getPath());
        prefs.putInt("height", getHeight());
        dispose();
        System.exit(0);
    }

    // ========================================================== dependencies

    private void setDeps(List<Path> list, boolean changed) {
        setDeps(list, javaPath, changed);
    }

    private void setDeps(List<Path> list, List<Path> jp, boolean changed) {
        List<Path> d = new ArrayList<>(list), j = new ArrayList<>(jp); // (they may be deps and javaPath themselves)
        deps.clear();
        deps.addAll(d);
        javaPath.clear();
        javaPath.addAll(j);
        depsChanged = changed;
        updateDepsButton();
    }

    private void updateDepsButton() {
        int n = deps.size() + javaPath.size();
        depsBtn.setText(n == 0 ? "Dependencies" : "Dependencies (" + n + ")");
        if (project != null) project.depsChanged();
    }

    /** a new list of dependencies, from the project view or the dialog: saved at once for a saved program */
    private void changeDeps(List<Path> list) {
        changeDeps(list, javaPath);
    }

    private void changeDeps(List<Path> list, List<Path> jp) {
        setDeps(list, jp, true);
        if (currentFile != null) {
            writeDeps();
            setStatus("Dependencies saved in " + Deps.fileFor(currentFile.toPath()).getFileName());
        } else {
            setStatus("Dependencies set; they are saved with the program");
        }
    }

    // ========================================================== project view

    private File initialProjectDir() {
        File d = new File(prefs.get("projectDir", ""));
        return d.isDirectory() ? d : workDir();
    }

    private void showProject(boolean on) {
        projectToggle.setSelected(on);
        if (!on && project.isVisible()) prefs.putInt("projectWidth", projectSplit.getDividerLocation());
        project.setVisible(on);
        projectSplit.setDividerSize(on ? 6 : 0);
        if (on) projectSplit.setDividerLocation(prefs.getInt("projectWidth", 240));
        prefs.putBoolean("projectVisible", on);
        projectSplit.revalidate();
    }

    private void chooseProjectFolder() {
        JFileChooser fc = new JFileChooser(project.root());
        fc.setDialogTitle("Open a folder as the project");
        fc.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
        if (fc.showOpenDialog(this) != JFileChooser.APPROVE_OPTION) return;
        showProject(true);
        project.setRoot(fc.getSelectedFile());
        prefs.put("projectDir", project.root().getPath());
    }

    private static File moved(File f, File from, File to) {
        Path a = f.toPath().toAbsolutePath().normalize(), p = from.toPath().toAbsolutePath().normalize();
        if (!a.startsWith(p)) return null;
        return to.toPath().toAbsolutePath().resolve(p.relativize(a)).toFile();
    }

    private ProjectView.Host projectHost() {
        return new ProjectView.Host() {
            public File currentFile() { return currentFile; }

            public String currentText() { return editor.getText().replace("\r", ""); }

            public List<Path> deps() { return deps; }

            public List<Path> javaPath() { return javaPath; }

            public void open(File f, int line) {
                if (!f.equals(currentFile)) {
                    openingFromProject = true;
                    try {
                        openFile(f);
                    } finally {
                        openingFromProject = false;
                    }
                }
                if (line > 0) gotoLine(line, false);
                else editor.requestFocusInWindow();
            }

            public void run(File f) {
                open(f, 0);
                if (f.equals(currentFile)) Ide.this.run();
            }

            public void editDeps() { Ide.this.editDeps(); }

            public void addDep(Path p) {
                if (p.getFileName().toString().toLowerCase(java.util.Locale.ROOT).endsWith(".jar") && Files.isRegularFile(p)
                        && !Deps.isObjectLibrary(p)) {
                    // a jar of Java classes: it goes on the Java class path
                    List<Path> j = new ArrayList<>(javaPath);
                    if (!j.contains(p)) j.add(p);
                    changeDeps(deps, j);
                    return;
                }
                List<Path> l = new ArrayList<>(deps);
                if (!l.contains(p)) l.add(p);
                changeDeps(l);
            }

            public void removeDep(Path p) {
                List<Path> l = new ArrayList<>(deps), j = new ArrayList<>(javaPath);
                for (List<Path> x : List.of(l, j)) {
                    x.remove(p.toAbsolutePath().normalize());
                    x.remove(p);
                }
                changeDeps(l, j);
            }

            public void renamed(File from, File to) {
                if (currentFile != null) {
                    File n = moved(currentFile, from, to);
                    if (n != null) {
                        currentFile = n;
                        displayName = n.getName();
                        setModified(modified);
                    }
                }
                boolean changed = false;
                List<Path> l = new ArrayList<>(), jl = new ArrayList<>();
                for (Path d : deps) {
                    File n = moved(d.toFile(), from, to);
                    l.add(n != null ? n.toPath() : d);
                    changed |= n != null;
                }
                for (Path d : javaPath) {
                    File n = moved(d.toFile(), from, to);
                    jl.add(n != null ? n.toPath() : d);
                    changed |= n != null;
                }
                if (changed) changeDeps(l, jl);
            }

            public void deleted(File f) {
                if (currentFile != null && moved(currentFile, f, f) != null) {
                    currentFile = null;
                    setModified(true);
                    setStatus("The file was deleted; the text is still in the editor (Save As to keep it)");
                }
            }

            public void status(String s) { setStatus(s); }
        };
    }

    private void writeDeps() {
        if (currentFile == null) return;
        try {
            Deps.write(currentFile.toPath(), deps, javaPath);
            depsChanged = false;
        } catch (IOException e) {
            error("Cannot save the dependencies: " + e.getMessage());
        }
    }

    private void editDeps() {
        Path dir = currentFile != null ? currentFile.getAbsoluteFile().getParentFile().toPath() : null;
        File start = dir != null ? dir.toFile() : new File(prefs.get("dir", System.getProperty("user.home")));
        String text = editor.getText().replace("\r", "");
        Path self = currentFile != null ? currentFile.toPath() : null;
        DepsDialog d = new DepsDialog(this, displayName, deps, javaPath, dir, start, (list, jp) -> {
            Compiler.Result r = Compiler.compile(text, displayName, dir, list, self, jp);
            if (!r.ok) throw new IllegalStateException((r.errorFile != null ? r.errorFile : displayName)
                    + (r.errorLine > 0 ? ":" + r.errorLine : "") + ": " + r.error);
            return r.externals;
        });
        d.setVisible(true);
        List<Path> res = d.result();
        if (res == null || res.equals(deps) && d.javaResult().equals(javaPath)) return;
        changeDeps(res, d.javaResult());
    }

    /** a source file named in a message (a dependency, or a file in a dependency folder or the program's folder) */
    private File findSource(String name) {
        List<Path> places = new ArrayList<>();
        for (Path p : deps) {
            if (p.getFileName() != null && p.getFileName().toString().equals(name) && Files.isRegularFile(p)) return p.toFile();
            if (Files.isDirectory(p)) places.add(p);
        }
        if (currentFile != null) places.add(currentFile.getAbsoluteFile().getParentFile().toPath());
        for (Path d : places) {
            Path f = d.resolve(name);
            if (Files.isRegularFile(f)) return f.toFile();
        }
        return null;
    }

    // ========================================================== debugger

    private void startDebugging() {
        debugPaused = false;
        debugView.reset();
        showDebugView(true);
        debugView.setRunning(true, false);
        editor.setEditable(false); // the lines must stay those of the program being debugged
        dbg.accept();
    }

    private void endDebugging() {
        if (dbg == null) return;
        dbg.dispose();
        dbg = null;
        debugPaused = false;
        clearExecLine();
        debugView.ended();
        editor.setEditable(true);
    }

    private void showDebugView(boolean on) {
        debugView.setVisible(on);
        if (on == (debugSplit.getDividerSize() > 0)) return;
        debugSplit.setDividerSize(on ? 6 : 0);
        if (on) {
            int w = debugSplit.getWidth();
            int want = prefs.getInt("debugWidth", 420);
            debugSplit.setDividerLocation(w > 0 ? Math.max(300, w - Math.min(want, w / 2)) : -1);
        } else {
            int w = debugSplit.getWidth() - debugSplit.getDividerLocation();
            if (w > 150) prefs.putInt("debugWidth", w);
        }
        debugSplit.revalidate();
    }

    private Debugger.Listener debugListener() {
        return new Debugger.Listener() {
            public void paused(List<Debugger.Frame> frames, String reason) {
                if (dbg == null) return;
                debugPaused = true;
                setRunState("Paused", Theme.c().execArrow);
                showDebugView(true);
                debugView.paused(frames, reason);
                Debugger.Frame f = frames.get(0);
                setStatus(reason + " in " + f.proc + " at line " + f.line + (f.file.equals(displayName) ? "" : " of " + f.file)
                        + "   F8 continue · F10 step over · F11 step into · Shift+F11 step out");
                toFront();
            }

            public void resumed() {
                debugPaused = false;
                clearExecLine();
                debugView.resumed();
                setRunState("Debugging", Theme.c().accent);
                setStatus("Running in the debugger...");
            }

            public void ended() {
                debugPaused = false;
                clearExecLine();
                debugView.ended();
            }

            public void message(String text, boolean error) {
                sys(text + "\n", error ? sErr : sSys);
            }
        };
    }

    private DebugView.Host debugHost() {
        return new DebugView.Host() {
            public void cont() { if (debugPaused) dbg.resume(); }

            public void stepOver() { if (debugPaused) dbg.stepOver(); }

            public void stepInto() { if (debugPaused) dbg.stepInto(); }

            public void stepOut() { if (debugPaused) dbg.stepOut(); }

            public void pause() { if (dbg != null && !debugPaused) dbg.pause(); }

            public void stop() { Ide.this.stop(); }

            public void close() {
                if (dbg != null) {
                    setStatus("The debugger panel comes back at the next stop; Stop ends the program");
                }
                showDebugView(false);
            }

            public void frameSelected(Debugger.Frame f) {
                showExecLine(f);
                if (dbg != null) dbg.variables(f, list -> {
                    if (f == debugView.selectedFrame()) debugView.showVariables(list);
                });
                debugView.refreshWatches();
            }

            public void loadElements(Debugger.Var array, java.util.function.Consumer<List<Debugger.Var>> done) {
                if (dbg != null && debugPaused) dbg.elements(array, done);
            }

            public void evaluate(List<String> exprs, java.util.function.Consumer<List<WatchEval.Result>> done) {
                Debugger.Frame f = debugView.selectedFrame();
                if (dbg != null && debugPaused && f != null) dbg.evaluate(f, exprs, done);
            }

            public void assign(String target, String method, String value, java.util.function.Consumer<String> done) {
                Debugger.Frame f = debugView.selectedFrame();
                if (dbg != null && debugPaused && f != null) dbg.assign(f, target, method, value, done);
                else done.accept("the program is not stopped");
            }

            public void conditionBreakpoints() { conditionBreakpointsDialog(); }

            public void watchesChanged(List<String> exprs) {
                prefs.put("watches", String.join("\n", exprs));
            }
        };
    }

    /** show the line of a frame in the editor (if it is in the file being edited) */
    private void showExecLine(Debugger.Frame f) {
        clearExecLine();
        if (!f.file.equals(displayName)) {
            // stopped in another file: show it in its tab
            stash();
            Tab other = null;
            for (Tab t : tabs) if (t.name.equals(f.file)) other = t;
            File src = other == null ? findSource(f.file) : null;
            if (other != null) select(other);
            else if (src != null) openFile(src);
            if (!f.file.equals(displayName)) {
                setStatus("Stopped in " + f.proc + " at line " + f.line + " of " + f.file + ", which cannot be found");
                return;
            }
            clearExecLine();
        }
        Element root = doc.getDefaultRootElement();
        if (f.line < 1 || f.line > root.getElementCount()) return;
        Element e = root.getElement(f.line - 1);
        try {
            execHighlight = editor.getHighlighter().addHighlight(e.getStartOffset(), e.getEndOffset(),
                    new LinePainter(Theme.c().execLine));
        } catch (BadLocationException ignored) {
            // ignore
        }
        gutter.setExecLine(f.line);
        gotoLine(f.line, false);
    }

    private void clearExecLine() {
        if (execHighlight != null) {
            editor.getHighlighter().removeHighlight(execHighlight);
            execHighlight = null;
        }
        gutter.setExecLine(0);
    }

    /** while stopped: the value of a variable under the mouse */
    private void installDebugHover() {
        editor.addMouseMotionListener(new MouseMotionAdapter() {
            @Override
            public void mouseMoved(MouseEvent e) {
                if (!debugPaused) {
                    if (editor.getToolTipText() != null) editor.setToolTipText(null);
                    return;
                }
                String w = wordAt(editor.viewToModel2D(e.getPoint()));
                Debugger.Var v = w == null ? null : debugView.topLevel().get(w.toUpperCase(java.util.Locale.ROOT));
                editor.setToolTipText(v == null ? null : "<html><b>" + DebugView.esc(v.name) + "</b> = "
                        + DebugView.esc(v.value.isEmpty() ? "(" + v.type + ")" : v.value) + "<br><font color='#777777'>"
                        + DebugView.esc(v.type) + "</font></html>");
            }
        });
    }

    private String wordAt(int off) {
        try {
            String t = doc.getText(0, doc.getLength());
            if (off < 0 || off >= t.length()) return null;
            int a = off, b = off;
            while (a > 0 && isNameChar(t.charAt(a - 1))) a--;
            while (b < t.length() && isNameChar(t.charAt(b))) b++;
            return a < b ? t.substring(a, b) : null;
        } catch (BadLocationException e) {
            return null;
        }
    }

    private static boolean isNameChar(char c) {
        return Character.isLetterOrDigit(c) || c == '_' || c == '#' || c == '@' || c == '$';
    }

    /** Run ▸ Add Watch: the selected text, or the name at the caret, as a starting point */
    private void addWatchDialog() {
        String sel = editor.getSelectedText();
        String start = sel != null && !sel.isBlank() && !sel.contains("\n") ? sel.trim() : wordAt(editor.getCaretPosition());
        String e = (String) JOptionPane.showInputDialog(this, "Expression to watch (evaluated each time the program stops):",
                "Add Watch", JOptionPane.PLAIN_MESSAGE, null, null, start == null ? "" : start);
        if (e == null || e.isBlank()) return;
        debugView.addWatch(e.trim());
        showDebugView(true);
    }

    private int caretLine() {
        return doc.getDefaultRootElement().getElementIndex(editor.getCaretPosition()) + 1;
    }

    // ---------------------------------------------------------------- breakpoints

    private java.util.Set<Integer> breakpointLines() {
        java.util.TreeSet<Integer> s = new java.util.TreeSet<>();
        Element root = doc.getDefaultRootElement();
        for (Position p : breakpoints) s.add(root.getElementIndex(Math.min(p.getOffset(), doc.getLength())) + 1);
        return s;
    }

    private void toggleBreakpoint(int line) {
        Element root = doc.getDefaultRootElement();
        if (line < 1 || line > root.getElementCount()) return;
        boolean had = breakpointLines().contains(line);
        if (had) {
            breakpoints.removeIf(p -> {
                boolean at = root.getElementIndex(Math.min(p.getOffset(), doc.getLength())) + 1 == line;
                if (at) bpConditions.remove(p);
                return at;
            });
        } else {
            try {
                breakpoints.add(doc.createPosition(root.getElement(line - 1).getStartOffset()));
            } catch (BadLocationException e) {
                return;
            }
        }
        breakpointsChanged();
        setStatus((had ? "Breakpoint removed from" : "Breakpoint set at") + " line " + line
                + (had || dbg != null ? "" : "   (Debug, Ctrl+F5, runs the program and stops there)"));
    }

    /** the breakpoints by line, with their conditions */
    private Map<Integer, Debugger.BpSpec> breakpointSpecs() { return breakpointSpecs(doc, breakpoints, bpConditions); }

    private static Map<Integer, Debugger.BpSpec> breakpointSpecs(StyledDocument doc, List<Position> breakpoints,
            Map<Position, Debugger.BpSpec> bpConditions) {
        Map<Integer, Debugger.BpSpec> m = new java.util.TreeMap<>();
        Element root = doc.getDefaultRootElement();
        for (Position p : breakpoints) {
            int line = root.getElementIndex(Math.min(p.getOffset(), doc.getLength())) + 1;
            Debugger.BpSpec s = bpConditions.get(p);
            if (s != null || !m.containsKey(line)) m.put(line, s != null ? s : new Debugger.BpSpec(null, 0));
        }
        return m;
    }

    private Position breakpointAt(int line) {
        Element root = doc.getDefaultRootElement();
        for (Position p : breakpoints) if (root.getElementIndex(Math.min(p.getOffset(), doc.getLength())) + 1 == line) return p;
        return null;
    }

    private void breakpointMenu(int line, java.awt.event.MouseEvent e) {
        Position p = breakpointAt(line);
        JPopupMenu m = new JPopupMenu();
        if (p == null) {
            m.add(menuItem("Add Breakpoint", () -> toggleBreakpoint(line)));
            m.add(menuItem("Add Conditional Breakpoint...", () -> editBreakpoint(line, false)));
            m.add(menuItem("Add Logpoint...", () -> editBreakpoint(line, true)));
        } else {
            Debugger.BpSpec s = bpConditions.get(p);
            boolean lp = s != null && s.logpoint();
            m.add(menuItem(lp ? "Edit Logpoint..." : s == null || s.plain() ? "Add Condition..." : "Edit Condition...", () -> editBreakpoint(line, lp)));
            if (lp) {
                m.add(menuItem("Change to a Breakpoint", () -> {
                    Debugger.BpSpec b = new Debugger.BpSpec(s.condition, s.hits);
                    if (b.plain()) bpConditions.remove(p);
                    else bpConditions.put(p, b);
                    breakpointsChanged();
                }));
            } else {
                m.add(menuItem("Change to a Logpoint...", () -> editBreakpoint(line, true)));
                if (s != null && !s.plain()) m.add(menuItem("Remove Condition", () -> {
                    bpConditions.remove(p);
                    breakpointsChanged();
                }));
            }
            m.add(menuItem(lp ? "Remove Logpoint" : "Remove Breakpoint", () -> toggleBreakpoint(line)));
        }
        m.show(e.getComponent(), e.getX(), e.getY());
    }

    private static JMenuItem menuItem(String text, Runnable r) {
        JMenuItem i = new JMenuItem(text);
        i.addActionListener(e -> r.run());
        return i;
    }

    /** set the condition of the breakpoint at line (making one if there is none) */
    private void editBreakpoint(int line, boolean asLog) {
        Element root = doc.getDefaultRootElement();
        if (line < 1 || line > root.getElementCount()) return;
        Position p = breakpointAt(line);
        Debugger.BpSpec s = p == null ? null : bpConditions.get(p);
        JTextField cond = new JTextField(s == null || s.condition == null ? "" : s.condition, 30);
        JSpinner hits = new JSpinner(new SpinnerNumberModel(s == null ? 1 : Math.max(1, s.hits), 1, 1_000_000, 1));
        JCheckBox logBox = new JCheckBox("Log a message instead of stopping (a logpoint)", asLog || s != null && s.logpoint());
        JTextField logText = new JTextField(s != null && s.log != null ? s.log : "", 30);
        logText.setToolTipText("<html>Shown in the output each time the line is reached;<br>{expression} is replaced by its value: "
                + "<tt>I = {I}, total {S * 2}</tt><br>{{ and }} are braces</html>");
        logText.setEnabled(logBox.isSelected());
        logBox.addActionListener(e -> {
            logText.setEnabled(logBox.isSelected());
            if (logBox.isSelected()) logText.requestFocusInWindow();
        });
        if (logBox.isSelected() && logText.getText().isEmpty()) logText.setText("line " + line + ": ");
        JLabel err = new JLabel(" ");
        err.setForeground(new Color(0xB71C1C));
        JPanel form = new JPanel(new GridBagLayout());
        GridBagConstraints c = new GridBagConstraints();
        c.anchor = GridBagConstraints.WEST;
        c.insets = new Insets(3, 3, 3, 3);
        c.gridx = 0;
        c.gridy = 0;
        c.gridwidth = 2;
        form.add(new JLabel("<html>Stop at line " + line + " only when the condition is true (a PL/I expression,<br>"
                + "<font color='#777777'>such as <tt>I = 10</tt>, <tt>MOD(I, 3) = 0</tt>, <tt>NAME = 'X' &amp; A(I) &gt; 0</tt>)."
                + "<br>Leave it empty to stop every time.</font></html>"), c);
        c.gridy = 1;
        c.gridwidth = 1;
        form.add(new JLabel("Condition:"), c);
        c.gridx = 1;
        c.fill = GridBagConstraints.HORIZONTAL;
        c.weightx = 1;
        form.add(cond, c);
        c.gridx = 0;
        c.gridy = 2;
        c.fill = GridBagConstraints.NONE;
        c.weightx = 0;
        form.add(new JLabel("Stop from hit:"), c);
        c.gridx = 1;
        JPanel hp = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        hp.add(hits);
        hp.add(new JLabel("   (counts the times the condition was true; 1: the first time)"));
        form.add(hp, c);
        c.gridx = 0;
        c.gridy = 3;
        c.gridwidth = 2;
        form.add(logBox, c);
        c.gridy = 4;
        c.gridwidth = 1;
        form.add(new JLabel("Message:"), c);
        c.gridx = 1;
        c.fill = GridBagConstraints.HORIZONTAL;
        form.add(logText, c);
        c.fill = GridBagConstraints.NONE;
        c.gridx = 1;
        c.gridy = 5;
        form.add(new JLabel("<html><font color='#777777'>e.g. <tt>I = {I}, S = {S}</tt>: each {expression} is replaced by its value</font></html>"), c);
        c.gridx = 0;
        c.gridy = 6;
        c.gridwidth = 2;
        form.add(err, c);
        while (true) {
            JOptionPane pane = new JOptionPane(form, JOptionPane.PLAIN_MESSAGE, JOptionPane.OK_CANCEL_OPTION) {
                @Override
                public void selectInitialValue() { (logBox.isSelected() ? logText : cond).requestFocusInWindow(); }
            };
            logText.addActionListener(e -> pane.setValue(JOptionPane.OK_OPTION));
            cond.addActionListener(e -> pane.setValue(JOptionPane.OK_OPTION));
            pane.createDialog(this, (p == null ? "Add" : "Edit") + " Conditional Breakpoint").setVisible(true);
            for (java.awt.event.ActionListener a : cond.getActionListeners()) cond.removeActionListener(a);
            for (java.awt.event.ActionListener a : logText.getActionListeners()) logText.removeActionListener(a);
            if (!Integer.valueOf(JOptionPane.OK_OPTION).equals(pane.getValue())) return;
            String t = cond.getText().trim();
            String bad = t.isEmpty() ? null : WatchEval.syntaxError(t);
            if (bad != null) {
                err.setText("The condition: " + bad);
                continue;
            }
            if (logBox.isSelected()) {
                if (logText.getText().isBlank()) {
                    err.setText("A logpoint needs a message");
                    continue;
                }
                bad = messageError(logText.getText());
                if (bad != null) {
                    err.setText("The message: " + bad);
                    continue;
                }
            }
            break;
        }
        Debugger.BpSpec spec = new Debugger.BpSpec(cond.getText(), (Integer) hits.getValue(), logBox.isSelected() ? logText.getText() : null);
        if (p == null) {
            try {
                p = doc.createPosition(root.getElement(line - 1).getStartOffset());
            } catch (BadLocationException e) {
                return;
            }
            breakpoints.add(p);
        }
        if (spec.plain()) bpConditions.remove(p);
        else bpConditions.put(p, spec);
        breakpointsChanged();
        setStatus((spec.logpoint() ? "Logpoint" : "Breakpoint") + " at line " + line + (spec.plain() ? "" : " " + spec.describe()));
    }

    // ---------------------------------------------------------------- condition (exception) breakpoints

    private static final String[][] COND_GROUPS = {
        {"Computational", "CONVERSION", "FIXEDOVERFLOW", "OVERFLOW", "UNDERFLOW", "ZERODIVIDE", "SIZE", "SUBSCRIPTRANGE",
            "STRINGRANGE", "STRINGSIZE"},
        {"Input and output", "ENDFILE", "ENDPAGE", "KEY", "RECORD", "TRANSMIT", "UNDEFINEDFILE", "NAME"},
        {"Other", "ERROR", "STORAGE", "AREA", "CHECK", "CONDITION", "ASSERTION"},
    };

    private java.util.Set<String> chosenConditions() {
        java.util.Set<String> s = new java.util.TreeSet<>();
        for (String c : prefs.get("condBreakpoints", "").split(",")) if (!c.isBlank()) s.add(c.trim());
        return s;
    }

    private void applyConditionBreakpoints() {
        if (dbg != null) dbg.setConditionBreakpoints(prefs.getBoolean("condUnhandled", true), prefs.getBoolean("condAll", false), chosenConditions());
    }

    /** choose the conditions that stop the program: unhandled ones, all, or particular ones when they are raised */
    private void conditionBreakpointsDialog() {
        JCheckBox unhandled = new JCheckBox("Unhandled conditions: stop where a condition no ON-unit handles is about to end the program",
                prefs.getBoolean("condUnhandled", true));
        JCheckBox all = new JCheckBox("All conditions: stop whenever any condition is raised, even one an ON-unit handles",
                prefs.getBoolean("condAll", false));
        java.util.Set<String> chosen = chosenConditions();
        Map<String, JCheckBox> boxes = new LinkedHashMap<>();
        JPanel groups = new JPanel(new GridLayout(1, COND_GROUPS.length, 12, 0));
        for (String[] g : COND_GROUPS) {
            JPanel col = new JPanel();
            col.setLayout(new BoxLayout(col, BoxLayout.Y_AXIS));
            col.setBorder(BorderFactory.createTitledBorder(g[0]));
            for (int i = 1; i < g.length; i++) {
                JCheckBox b = new JCheckBox(g[i].equals("CONDITION") ? "CONDITION(any name)" : g[i], chosen.contains(g[i]));
                if (g[i].equals("CONDITION")) b.setToolTipText("programmer-defined conditions: SIGNAL CONDITION(name)");
                boxes.put(g[i], b);
                col.add(b);
            }
            groups.add(col);
        }
        Runnable sync = () -> {
            for (JCheckBox b : boxes.values()) b.setEnabled(!all.isSelected());
        };
        all.addActionListener(e -> sync.run());
        sync.run();
        JPanel p = new JPanel(new BorderLayout(0, 8));
        JPanel top = new JPanel(new GridLayout(0, 1));
        top.add(unhandled);
        top.add(all);
        top.add(new JLabel("<html><font color='#777777'>Or stop when one of these is raised, before its ON-unit runs "
                + "(Step Into then goes into the ON-unit):</font></html>"));
        p.add(top, BorderLayout.NORTH);
        p.add(groups, BorderLayout.CENTER);
        if (JOptionPane.showConfirmDialog(this, p, "Stop on Conditions", JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE)
                != JOptionPane.OK_OPTION) return;
        List<String> sel = new ArrayList<>();
        for (Map.Entry<String, JCheckBox> e : boxes.entrySet()) if (e.getValue().isSelected()) sel.add(e.getKey());
        prefs.putBoolean("condUnhandled", unhandled.isSelected());
        prefs.putBoolean("condAll", all.isSelected());
        prefs.put("condBreakpoints", String.join(",", sel));
        applyConditionBreakpoints();
        setStatus(all.isSelected() ? "The debugger stops at every condition raised"
                : sel.isEmpty() ? (unhandled.isSelected() ? "The debugger stops at unhandled conditions" : "The debugger does not stop at conditions")
                : "The debugger stops when " + String.join(", ", sel) + " " + (sel.size() == 1 ? "is" : "are") + " raised"
                        + (unhandled.isSelected() ? ", and at unhandled conditions" : ""));
    }

    /** what is wrong with one of a logpoint message's {expressions}, or null */
    private static String messageError(String template) {
        String[] bad = {null};
        Debugger.interpolate(template, e -> {
            String x = WatchEval.syntaxError(e);
            if (x != null && bad[0] == null) bad[0] = "{" + e + "}: " + x;
            return "";
        });
        return bad[0];
    }

    private void clearBreakpoints() {
        bpConditions.clear();
        breakpoints.clear();
        breakpointsChanged();
    }

    private void breakpointsChanged() {
        gutter.repaint();
        saveBreakpoints();
        if (dbg != null) dbg.setBreakpoints(displayName, breakpointSpecs());
    }

    private java.util.prefs.Preferences bpPrefs() { return prefs.node("breakpoints"); }

    private static String bpKey(File f) { return Integer.toHexString(f.getAbsolutePath().hashCode()); }

    /** breakpoints are remembered for each saved file */
    private void saveBreakpoints() {
        if (currentFile == null) return;
        java.util.Set<Integer> lines = breakpointLines();
        if (lines.isEmpty()) {
            bpPrefs().remove(bpKey(currentFile));
            return;
        }
        StringBuilder sb = new StringBuilder(currentFile.getAbsolutePath()).append('\n');
        for (int l : lines) sb.append(l).append(',');
        for (Map.Entry<Integer, Debugger.BpSpec> e : breakpointSpecs().entrySet()) {
            Debugger.BpSpec s = e.getValue();
            if (!s.plain()) sb.append('\n').append(e.getKey()).append('\t').append(s.hits).append('\t')
                    .append(s.condition == null ? "" : s.condition.replace('\n', ' ').replace('\t', ' '))
                    .append('\t').append(s.log == null ? "" : s.log.replace('\n', ' ').replace('\t', ' '));
        }
        String v = sb.toString();
        if (v.length() < java.util.prefs.Preferences.MAX_VALUE_LENGTH) bpPrefs().put(bpKey(currentFile), v);
    }

    /** after a file is opened: its remembered breakpoints */
    private void loadBreakpoints() {
        breakpoints.clear();
        bpConditions.clear();
        if (currentFile != null) {
            String v = bpPrefs().get(bpKey(currentFile), null);
            if (v != null && v.startsWith(currentFile.getAbsolutePath() + "\n")) {
                Element root = doc.getDefaultRootElement();
                String[] rows = v.substring(v.indexOf('\n') + 1).split("\n");
                for (int i = 1; i < rows.length; i++) {
                    String[] f = rows[i].split("\t", 4);
                    try {
                        int line = Integer.parseInt(f[0]);
                        if (line < 1 || line > root.getElementCount()) continue;
                        Position p = doc.createPosition(root.getElement(line - 1).getStartOffset());
                        breakpoints.add(p);
                        bpConditions.put(p, new Debugger.BpSpec(f.length > 2 ? f[2] : null, f.length > 1 ? Integer.parseInt(f[1]) : 0,
                                f.length > 3 ? f[3] : null));
                    } catch (NumberFormatException | BadLocationException ignored) {
                        // skip it
                    }
                }
                for (String n : rows[0].split(",")) {
                    try {
                        int line = Integer.parseInt(n.trim());
                        if (line >= 1 && line <= root.getElementCount() && breakpointAt(line) == null)
                            breakpoints.add(doc.createPosition(root.getElement(line - 1).getStartOffset()));
                    } catch (NumberFormatException | BadLocationException ignored) {
                        // skip it
                    }
                }
            }
        }
        gutter.repaint();
    }

    // ========================================================== compile / run

    private void setStatus(String s) {
        status.setText(s);
    }

    private void error(String msg) {
        JOptionPane.showMessageDialog(this, msg, TITLE, JOptionPane.ERROR_MESSAGE);
    }

    private void sys(String text, AttributeSet style) {
        try {
            cdoc.insertString(cdoc.getLength(), text, style);
        } catch (BadLocationException ignored) {
            // ignore
        }
        console.setCaretPosition(cdoc.getLength());
    }

    /** Compile the editor contents; report problems in the console. Returns null on error. */
    private Compiler.Result compile(boolean clear) {
        if (clear) console.setText("");
        clearErrorMark();
        long t0 = System.nanoTime();
        // external procedures this file calls but does not define are looked for as NAME.pli next to it
        Path dir = currentFile != null ? currentFile.getAbsoluteFile().getParentFile().toPath() : null;
        Compiler.Result r = Compiler.compile(editor.getText().replace("\r", ""), displayName, dir, deps,
                currentFile != null ? currentFile.toPath() : null, javaPath);
        long ms = (System.nanoTime() - t0) / 1_000_000;
        for (String w : r.warnings) sys(w + "\n", sWarn);
        if (!r.ok) {
            boolean here = r.errorFile == null || r.errorFile.equals(displayName);
            String file = here ? displayName : r.errorFile;
            sys(file + (r.errorLine > 0 ? ":" + r.errorLine : "") + ": error: " + r.error + "\n", sErr);
            setStatus("Compilation failed" + (r.errorLine > 0 ? " at line " + r.errorLine + (here ? "" : " of " + file) : ""));
            setRunState("Error", Theme.c().bad);
            if (r.errorLine > 0 && !here) {
                // the error is in another file (a dependency or an included file): open it
                File other = findSource(file);
                if (other != null) {
                    openFile(other);
                    here = file.equals(displayName);
                }
            }
            if (r.errorLine > 0 && here) gotoLine(r.errorLine, true);
            Toolkit.getDefaultToolkit().beep();
            return null;
        }
        setStatus("Compiled " + r.className + (r.classes.size() > 1 ? " (" + r.classes.size() + " classes)" : "") + " in " + ms + " ms"
                + (r.warnings.isEmpty() ? "" : " with " + r.warnings.size() + " warning(s)"));
        return r;
    }

    private void compileOnly() {
        Compiler.Result r = compile(true);
        if (r == null) return;
        sys("Compiled successfully: class " + r.className + ", " + r.classBytes.length + " bytes of bytecode\n", sOk);
        if (!r.externals.isEmpty()) {
            StringBuilder sb = new StringBuilder("External procedures:");
            for (Map.Entry<String, String> e : r.externals.entrySet()) sb.append("  ").append(e.getKey()).append(" (").append(e.getValue()).append(")");
            sys(sb + "\n", sSys);
        }
    }

    /** working folder for programs that have not been saved */
    private static File workDir() {
        File d = new File(System.getProperty("user.home"), "pli-work");
        if (!d.isDirectory() && !d.mkdirs()) return new File(System.getProperty("user.home"));
        return d;
    }

    private static Path runtimeClasspath() {
        try {
            return Paths.get(pli.runtime.RT.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        } catch (URISyntaxException | SecurityException e) {
            throw new IllegalStateException("cannot locate the PL/I run-time library", e);
        }
    }

    private void run() {
        run(false);
    }

    private void debug() {
        run(true);
    }

    private void run(boolean debug) {
        if (process != null) {
            if (debugPaused) {
                dbg.resume(); // F5 while stopped in the debugger: go on
                return;
            }
            setStatus("A program is already running — stop it first");
            return;
        }
        Compiler.Result r = compile(true);
        if (r == null) return;
        Path dir;
        try {
            dir = Files.createTempDirectory(workRoot, "run");
            dir.toFile().deleteOnExit();
            for (Map.Entry<String, byte[]> e : r.classes.entrySet()) {
                Path cf = dir.resolve(e.getKey() + ".class");
                Files.write(cf, e.getValue());
                cf.toFile().deleteOnExit();
            }
        } catch (IOException e) {
            error("Cannot write program: " + e.getMessage());
            return;
        }
        String java = Paths.get(System.getProperty("java.home"), "bin", "java").toString();
        // the parallel collector: stores into large CHAR or BIT arrays are several times faster than with G1
        List<String> cmd = new ArrayList<>(List.of(java, "-Xss64m"));
        String javaOpts = System.getenv("JDK_JAVA_OPTIONS") + " " + System.getenv("JAVA_TOOL_OPTIONS");
        if (!javaOpts.contains("GC")) cmd.add("-XX:+UseParallelGC");
        if (debug) {
            dbg = new Debugger(r.debug, debugListener());
            try {
                String addr = dbg.listen();
                cmd.add("-agentlib:jdwp=transport=dt_socket,server=n,suspend=y,address=" + addr);
                cmd.add("-Dpli.debug=true");
            } catch (Exception e) {
                dbg.dispose();
                dbg = null;
                error("Cannot start the debugger: " + e.getMessage());
                return;
            }
            stash();
            for (Tab t : tabs) {
                if (t == tab) dbg.setBreakpoints(displayName, breakpointSpecs());
                else dbg.setBreakpoints(t.name, breakpointSpecs(t.doc, t.bps, t.conds));
            }
            applyConditionBreakpoints();
        }
        // the program's classes, the run-time library, then the Java classes it calls (its Java class path)
        StringBuilder cp = new StringBuilder(dir + File.pathSeparator + runtimeClasspath());
        for (Path j : javaPath) cp.append(File.pathSeparator).append(j);
        cmd.addAll(List.of("-cp", cp.toString(), r.className));
        ProcessBuilder pb = new ProcessBuilder(cmd);
        // files the program opens are relative to the source file's folder (or ~/pli-work for an unsaved one)
        File cwd = currentFile != null ? currentFile.getAbsoluteFile().getParentFile() : workDir();
        pb.directory(cwd);
        Process p;
        try {
            p = pb.start();
        } catch (IOException e) {
            if (dbg != null) {
                dbg.dispose();
                dbg = null;
            }
            error("Cannot start the Java runtime: " + e.getMessage());
            return;
        }
        if (dbg != null) startDebugging();
        process = p;
        processIn = new OutputStreamWriter(p.getOutputStream(), StandardCharsets.UTF_8);
        setRunning(true);
        sys((dbg != null ? "▶ Debugging " : "▶ Running ") + r.className + (currentFile == null ? "   (files it creates go in " + cwd + ")" : "") + "\n", sSys);
        setStatus("Running " + r.className + "...  type input below, if the program reads any");
        input.requestFocusInWindow();
        long start = System.nanoTime();
        StringBuilder errText = new StringBuilder();
        Thread tOut = pump(p.getInputStream(), sOut, null);
        Thread tErr = pump(p.getErrorStream(), sErr, errText);
        Thread waiter = new Thread(() -> {
            int code;
            try {
                code = p.waitFor();
                tOut.join();
                tErr.join();
            } catch (InterruptedException e) {
                return;
            }
            double secs = (System.nanoTime() - start) / 1e9;
            int exit = code;
            SwingUtilities.invokeLater(() -> finished(p, exit, secs, errText.toString()));
        }, "pli-wait");
        waiter.setDaemon(true);
        waiter.start();
    }

    private Thread pump(InputStream in, AttributeSet style, StringBuilder copy) {
        Thread t = new Thread(() -> {
            try (Reader r = new InputStreamReader(in, StandardCharsets.UTF_8)) {
                char[] buf = new char[8192];
                int n;
                // logpoints' messages come between Dbg.LOG_START and LOG_END (perhaps split over reads)
                boolean inLog = false;
                StringBuilder log = new StringBuilder();
                while ((n = r.read(buf)) > 0) {
                    String chunk = new String(buf, 0, n);
                    StringBuilder plain = new StringBuilder();
                    List<Object[]> parts = new ArrayList<>();
                    for (int i = 0; i < chunk.length(); i++) {
                        char c = chunk.charAt(i);
                        if (!inLog && c == pli.runtime.Dbg.LOG_START) {
                            inLog = true;
                            if (plain.length() > 0) parts.add(new Object[] {plain.toString(), false});
                            plain.setLength(0);
                        } else if (inLog && c == pli.runtime.Dbg.LOG_END) {
                            inLog = false;
                            parts.add(new Object[] {log.toString(), true});
                            log.setLength(0);
                        } else {
                            (inLog ? log : plain).append(c);
                        }
                    }
                    if (plain.length() > 0) parts.add(new Object[] {plain.toString(), false});
                    for (Object[] part : parts) {
                        String s = (String) part[0];
                        if ((Boolean) part[1]) {
                            SwingUtilities.invokeLater(() -> appendLog(s));
                            continue;
                        }
                        if (copy != null) synchronized (copy) {
                            copy.append(s);
                        }
                        SwingUtilities.invokeLater(() -> appendLimited(s, style));
                    }
                }
            } catch (IOException ignored) {
                // process ended
            }
        }, "pli-pump");
        t.setDaemon(true);
        t.start();
        return t;
    }

    private static final int CONSOLE_LIMIT = 2_000_000;

    /** True right after echoing typed input, so the program's next newline is not doubled. */
    private boolean echoed = false;

    private boolean endsWithSpace() {
        try {
            if (cdoc.getLength() == 0) return true;
            return Character.isWhitespace(cdoc.getText(cdoc.getLength() - 1, 1).charAt(0));
        } catch (BadLocationException e) {
            return true;
        }
    }

    /** a logpoint's message, on a line of its own */
    private void appendLog(String s) {
        appendLimited(endsWithNewline() ? "" : "\n", sOut);
        afterLog = false;
        sys(s, sLog);
        afterLog = true;
    }

    private void appendLimited(String s, AttributeSet style) {
        if (afterLog && !s.isEmpty()) {
            afterLog = false;
            if (!s.startsWith("\n")) s = "\n" + s;
        }
        if (style == sOut) {
            if (echoed && s.startsWith("\n")) s = s.substring(1);
            echoed = false;
        }
        try {
            cdoc.insertString(cdoc.getLength(), s, style);
            if (cdoc.getLength() > CONSOLE_LIMIT) cdoc.remove(0, cdoc.getLength() - CONSOLE_LIMIT / 2);
        } catch (BadLocationException ignored) {
            // ignore
        }
        console.setCaretPosition(cdoc.getLength());
    }

    // group 1: the line; group 2: the file, when it names one (an included file or another unit)
    private static final Pattern RUNTIME_LINE = Pattern.compile("at line (\\d+)(?: of (\\S+))?");
    private static final Pattern COMPILE_LINE = Pattern.compile("^(\\S+?):(\\d+): (?:error|warning)");
    private static final Pattern FILE_ERROR = Pattern.compile("^(\\S+?): error:");
    // the form plic wrote warnings in up to 0.8.1 (COMPILE_LINE matches the current one)
    private static final Pattern WARN_LINE = Pattern.compile("^(\\S+?): (?:warning|note): line (\\d+)");

    /** the line in the edited file that a message refers to, or 0 if it is about another file */
    /** a message about another file (a dependency): open that file at the line */
    private void openMessageFile(String msg) {
        for (Pattern pt : new Pattern[] {WARN_LINE, COMPILE_LINE, FILE_ERROR}) {
            Matcher m = pt.matcher(msg);
            if (!m.find() || m.group(1).equals(displayName)) continue;
            String name = m.group(1);
            File f = name.endsWith(".deps") && currentFile != null ? Deps.fileFor(currentFile.toPath()).toFile() : findSource(name);
            if (f == null) return;
            if (name.endsWith(".deps")) {
                editDeps();
                return;
            }
            int line = m.groupCount() >= 2 && m.group(2) != null ? Integer.parseInt(m.group(2)) : 0;
            openFile(f);
            if (line > 0) gotoLine(line, true);
            return;
        }
    }

    private int messageLine(String msg) {
        Matcher m = WARN_LINE.matcher(msg);
        if (m.find()) return m.group(1).equals(displayName) ? Integer.parseInt(m.group(2)) : 0;
        m = COMPILE_LINE.matcher(msg);
        if (m.find()) return m.group(1).equals(displayName) ? Integer.parseInt(m.group(2)) : 0;
        m = RUNTIME_LINE.matcher(msg);
        if (m.find()) return m.group(2) == null || m.group(2).equals(displayName) ? Integer.parseInt(m.group(1)) : 0;
        return 0;
    }

    private void finished(Process p, int code, double secs, String err) {
        if (process != p) return;
        process = null;
        processIn = null;
        endDebugging();
        setRunning(false);
        boolean killed = code == 143 || code == 137;
        String msg = killed ? "■ Stopped" : "■ Finished with exit code " + code;
        sys((cdoc.getLength() > 0 && !endsWithNewline() ? "\n" : "") + msg + String.format("  (%.2f s)%n", secs),
                code == 0 ? sSys : sErr);
        setStatus(killed ? "Program stopped" : code == 0 ? "Program finished" : "Program ended with an error (exit code " + code + ")");
        setRunState(killed ? "Stopped" : code == 0 ? "Finished" : "Failed", killed ? null : code == 0 ? Theme.c().good : Theme.c().bad);
        if (code != 0) {
            for (String line : err.split("\n")) {
                if (!line.contains("condition raised")) continue;
                int n = messageLine(line);
                if (n > 0) gotoLine(n, true);
                break;
            }
        }
    }

    private boolean endsWithNewline() {
        try {
            return cdoc.getText(cdoc.getLength() - 1, 1).equals("\n");
        } catch (BadLocationException e) {
            return true;
        }
    }

    private void jumpFromConsole(int offset) {
        try {
            Element root = cdoc.getDefaultRootElement();
            Element e = root.getElement(root.getElementIndex(offset));
            String line = cdoc.getText(e.getStartOffset(), e.getEndOffset() - e.getStartOffset());
            int n = messageLine(line.trim());
            if (n > 0) gotoLine(n, line.contains("error") || line.contains("condition"));
            else openMessageFile(line.trim());
        } catch (BadLocationException | NumberFormatException ignored) {
            // not an error line
        }
    }

    private void sendInput() {
        Writer w = processIn;
        if (w == null) {
            setStatus("No program is running — press F5 to run one");
            return;
        }
        String s = input.getText();
        input.setText("");
        sys((endsWithSpace() ? "" : " ") + s + "\n", sIn);
        echoed = true;
        try {
            w.write(s + "\n");
            w.flush();
        } catch (IOException e) {
            setStatus("The program is no longer reading input");
        }
    }

    private void sendEof() {
        Writer w = processIn;
        if (w == null) return;
        if (!input.getText().isEmpty()) sendInput();
        try {
            w.close();
        } catch (IOException ignored) {
            // ignore
        }
        processIn = null;
        sys("[end of input]\n", sSys);
        setRunning(true);
    }

    private void stop() {
        Process p = process;
        if (p == null) return;
        p.descendants().forEach(ProcessHandle::destroyForcibly);
        p.destroyForcibly();
    }

    /** the status bar's indicator: a coloured dot and a word (color null: grey) */
    private void setRunState(String text, Color color) {
        Color c = color != null ? color : Theme.c().textDim;
        runState.setText(text);
        runState.setForeground(c);
        runState.setIcon(new Icon() {
            public void paintIcon(Component comp, Graphics g0, int x, int y) {
                Graphics2D g = (Graphics2D) g0.create();
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g.setColor(c);
                g.fillOval(x + 1, y + 2, 8, 8);
                g.dispose();
            }

            public int getIconWidth() { return 10; }

            public int getIconHeight() { return 12; }
        });
    }

    private void setRunning(boolean running) {
        if (running) setRunState(dbg != null ? "Debugging" : "Running", Theme.c().accent);
        runBtn.setEnabled(!running);
        debugBtn.setEnabled(!running);
        compileBtn.setEnabled(!running);
        stopBtn.setEnabled(running);
        boolean canType = running && processIn != null;
        input.setEnabled(canType);
        sendBtn.setEnabled(canType);
        eofBtn.setEnabled(canType);
    }

    // ============================================================ reference

    private BuiltinHelp builtinHelp;

    /** Help ▸ Built-in Functions: at the built-in whose name the caret is on, if it is on one */
    private void showBuiltins() {
        int c = editor.getCaretPosition();
        String w = wordAt(c);
        if (w == null && c > 0) w = wordAt(c - 1);
        if (builtinHelp == null) {
            builtinHelp = new BuiltinHelp(monoFont(13), s -> {
                if (!editor.isEditable()) return;
                int k = s.indexOf("$0");
                String t = s.replace("$0", "");
                editor.replaceSelection(t);
                if (k >= 0) editor.setCaretPosition(editor.getCaretPosition() - (t.length() - k));
                toFront();
                editor.requestFocusInWindow();
            });
        }
        builtinHelp.open(this, w);
    }

    private void showReference() {
        String ref = "";
        try (InputStream in = Ide.class.getResourceAsStream("reference.txt")) {
            if (in != null) ref = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException ignored) {
            // ignore
        }
        JTextArea ta = new JTextArea(ref);
        ta.setEditable(false);
        ta.setFont(monoFont(13));
        ta.setCaretPosition(0);
        JScrollPane sp = new JScrollPane(ta);
        sp.setPreferredSize(new Dimension(760, 560));
        JDialog d = new JDialog(this, "PL/I Quick Reference", false);
        d.setContentPane(sp);
        d.pack();
        d.setLocationRelativeTo(this);
        d.setVisible(true);
    }
}
