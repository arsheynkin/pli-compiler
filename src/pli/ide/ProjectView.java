package pli.ide;

import pli.compiler.Deps;

import javax.swing.*;
import javax.swing.event.TreeExpansionEvent;
import javax.swing.event.TreeWillExpandListener;
import javax.swing.tree.*;
import java.awt.*;
import java.awt.datatransfer.StringSelection;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The project view: the files of a project folder as a tree, with the procedures of each PL/I
 * source (its outline) and the dependencies of the program being edited.
 */
final class ProjectView extends JPanel {
    /** what the view needs from the IDE */
    interface Host {
        File currentFile();
        String currentText();
        List<Path> deps();
        /** the Java class path of the current program (java: lines of its NAME.deps) */
        default List<Path> javaPath() { return List.of(); }
        /** open f in the editor (asking to save the current one first) and go to line (0: none) */
        void open(File f, int line);
        void run(File f);
        void editDeps();
        void addDep(Path p);
        void removeDep(Path p);
        /** a file (or a folder containing it) was renamed or moved */
        void renamed(File from, File to);
        void deleted(File f);
        void status(String s);
    }

    enum Kind { ROOT, DIR, PLI, DEPS, JAR, TEXT, FILE, PROC, ENTRY, DEPGROUP, DEP, NAME, NONE }

    /** a tree node's content */
    static final class Item {
        final Kind kind;
        final File file;
        final String name;
        final int line;
        boolean main;
        /** for a DEP: what kind of dependency */
        Kind depKind;
        /** for a DEP: an entry of the Java class path */
        boolean java;

        Item(Kind kind, File file, String name, int line) {
            this.kind = kind;
            this.file = file;
            this.name = name;
            this.line = line;
        }

        String key() { return kind + "|" + (file == null ? "" : file.getAbsolutePath()) + "|" + name; }

        @Override
        public String toString() { return name; }
    }

    private final Host host;
    private final DefaultMutableTreeNode top = new DefaultMutableTreeNode();
    private final DefaultTreeModel model = new DefaultTreeModel(top);
    private final JTree tree = new JTree(model);
    private final JLabel title = new JLabel();
    private File root;
    private String lastSignature = "";
    private final javax.swing.Timer poll;

    ProjectView(Host host, File root) {
        super(new BorderLayout());
        this.host = host;
        this.root = root;

        tree.setRootVisible(false);
        tree.setShowsRootHandles(true);
        tree.setCellRenderer(new Renderer());
        tree.setRowHeight(0);
        tree.setToggleClickCount(0);
        tree.getSelectionModel().setSelectionMode(TreeSelectionModel.SINGLE_TREE_SELECTION);
        tree.addTreeWillExpandListener(new TreeWillExpandListener() {
            public void treeWillExpand(TreeExpansionEvent e) { load((DefaultMutableTreeNode) e.getPath().getLastPathComponent()); }
            public void treeWillCollapse(TreeExpansionEvent e) {}
        });
        tree.addMouseListener(new MouseAdapter() {
            @Override
            public void mousePressed(MouseEvent e) { popup(e); }

            @Override
            public void mouseReleased(MouseEvent e) { popup(e); }

            @Override
            public void mouseClicked(MouseEvent e) {
                if (e.getClickCount() == 2 && SwingUtilities.isLeftMouseButton(e)) {
                    TreePath p = tree.getPathForLocation(e.getX(), e.getY());
                    if (p != null) activate((DefaultMutableTreeNode) p.getLastPathComponent());
                }
            }
        });
        tree.getInputMap().put(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0), "activate");
        tree.getActionMap().put("activate", act(() -> {
            DefaultMutableTreeNode n = selected();
            if (n != null) activate(n);
        }));
        tree.getInputMap().put(KeyStroke.getKeyStroke(KeyEvent.VK_DELETE, 0), "delete");
        tree.getActionMap().put("delete", act(() -> {
            Item it = selectedItem();
            if (it != null && it.file != null && (it.kind == Kind.DIR || isFileKind(it.kind))) delete(it.file);
        }));
        tree.getInputMap().put(KeyStroke.getKeyStroke(KeyEvent.VK_F2, 0), "rename");
        tree.getActionMap().put("rename", act(() -> {
            Item it = selectedItem();
            if (it != null && it.file != null && (it.kind == Kind.DIR || isFileKind(it.kind))) rename(it.file);
        }));
        ToolTipManager.sharedInstance().registerComponent(tree);

        JPanel head = new JPanel(new BorderLayout(4, 0)) {
            @Override
            public void updateUI() {
                super.updateUI();
                setBackground(Theme.c().header);
                setBorder(BorderFactory.createEmptyBorder(2, 10, 2, 4));
                title.setForeground(Theme.c().textDim);
            }
        };
        head.updateUI();
        title.setFont(title.getFont().deriveFont(Font.BOLD, 11f));
        head.add(title, BorderLayout.CENTER);
        JPanel hb = new JPanel(new FlowLayout(FlowLayout.RIGHT, 0, 0));
        hb.setOpaque(false);
        hb.add(FindBar.flat(Icons.get("new", null), "New PL/I file in the project folder", () -> newFile(root)));
        hb.add(FindBar.flat(Icons.get("open", null), "Choose the project folder", this::chooseRoot));
        hb.add(FindBar.flat(Icons.get("refresh", null), "Refresh", this::refresh));
        head.add(hb, BorderLayout.EAST);

        JScrollPane sp = new JScrollPane(tree);
        sp.setBorder(BorderFactory.createMatteBorder(1, 0, 0, 0, Theme.c().border));
        add(head, BorderLayout.NORTH);
        add(sp, BorderLayout.CENTER);
        setMinimumSize(new Dimension(120, 100));

        rebuild();
        poll = new javax.swing.Timer(2500, e -> {
            if (isShowing() && !signature().equals(lastSignature)) refresh();
        });
        poll.start();
    }

    // ================================================================ public

    File root() { return root; }

    void setRoot(File r) {
        if (r == null || r.equals(root)) return;
        root = r.getAbsoluteFile();
        rebuild();
        expandItem(Kind.ROOT, root, null);
    }

    /** the file being edited changed (opened, saved, renamed) */
    void currentChanged(boolean follow) {
        File f = host.currentFile();
        if (follow && f != null && root != null && !isUnder(f, root)) {
            setRoot(f.getAbsoluteFile().getParentFile());
            return;
        }
        refresh();
        if (f != null) reveal(f);
    }

    /** the editor's text changed: the outline of the file being edited is out of date */
    void textChanged() {
        File f = host.currentFile();
        if (f == null) return;
        for (DefaultMutableTreeNode n : nodes()) {
            Item it = item(n);
            if (it != null && it.kind == Kind.PLI && it.file.equals(f) && loaded(n)) reloadChildren(n);
        }
    }

    void depsChanged() { refresh(); }

    void refresh() {
        Set<String> open = expandedKeys();
        String sel = selectedItem() != null ? selectedItem().key() : null;
        rebuild();
        restore(open, sel);
    }

    // ================================================================ building

    private void rebuild() {
        top.removeAllChildren();
        List<Path> deps = host.deps(), javaPath = host.javaPath();
        if (!deps.isEmpty() || !javaPath.isEmpty()) {
            File cf = host.currentFile();
            Item g = new Item(Kind.DEPGROUP, null, "Dependencies" + (cf != null ? " of " + cf.getName() : ""), 0);
            DefaultMutableTreeNode gn = new DefaultMutableTreeNode(g);
            for (Path p : deps) {
                File f = p.toFile();
                Item d = new Item(Kind.DEP, f, Deps.relative(cf != null ? cf.getAbsoluteFile().getParentFile().toPath() : null, p), 0);
                Deps.Kind k = Deps.kind(p);
                d.depKind = k == Deps.Kind.FOLDER ? Kind.DIR : k == Deps.Kind.LIBRARY ? Kind.JAR : k == Deps.Kind.SOURCE ? Kind.PLI
                        : Kind.NONE;
                DefaultMutableTreeNode dn = new DefaultMutableTreeNode(d);
                if (d.depKind != Kind.NONE) dn.add(placeholder());
                gn.add(dn);
            }
            for (Path p : javaPath) {
                // a jar or folder of Java classes: shown, but not opened up
                Item d = new Item(Kind.DEP, p.toFile(),
                        "java: " + Deps.relative(cf != null ? cf.getAbsoluteFile().getParentFile().toPath() : null, p), 0);
                d.java = true;
                d.depKind = Files.isDirectory(p) ? Kind.DIR : Files.exists(p) ? Kind.JAR : Kind.NONE;
                gn.add(new DefaultMutableTreeNode(d));
            }
            top.add(gn);
        }
        if (root != null) {
            Item r = new Item(Kind.ROOT, root, root.getName().isEmpty() ? root.getPath() : root.getName(), 0);
            DefaultMutableTreeNode rn = new DefaultMutableTreeNode(r);
            rn.add(placeholder());
            top.add(rn);
            title.setText("PROJECT");
            title.setToolTipText(root.getPath());
        } else {
            title.setText("PROJECT");
        }
        model.reload();
        lastSignature = signature();
        if (root != null) expandItem(Kind.ROOT, root, null);
    }

    private static DefaultMutableTreeNode placeholder() {
        return new DefaultMutableTreeNode(new Item(Kind.NONE, null, "…", 0));
    }

    private static boolean loaded(DefaultMutableTreeNode n) {
        return !(n.getChildCount() == 1 && item((DefaultMutableTreeNode) n.getFirstChild()).kind == Kind.NONE
                && item((DefaultMutableTreeNode) n.getFirstChild()).name.equals("…"));
    }

    /** fill in the children of n (when it is first expanded) */
    private void load(DefaultMutableTreeNode n) {
        if (loaded(n)) return;
        reloadChildren(n);
    }

    private void reloadChildren(DefaultMutableTreeNode n) {
        Item it = item(n);
        if (it == null) return;
        Set<String> open = expandedKeys();
        n.removeAllChildren();
        Kind k = it.kind == Kind.DEP ? it.depKind : it.kind;
        switch (k) {
            case ROOT:
            case DIR:
                for (DefaultMutableTreeNode c : listDir(it.file)) n.add(c);
                break;
            case PLI:
                for (DefaultMutableTreeNode c : outline(it.file)) n.add(c);
                break;
            case JAR:
                try {
                    for (String s : Deps.provides(it.file.toPath()))
                        n.add(new DefaultMutableTreeNode(new Item(Kind.NAME, it.file, s, 0)));
                } catch (Exception e) {
                    n.add(new DefaultMutableTreeNode(new Item(Kind.NONE, null, "not a PL/I object library", 0)));
                }
                break;
            default:
                break;
        }
        if (n.getChildCount() == 0 && (k == Kind.ROOT || k == Kind.DIR))
            n.add(new DefaultMutableTreeNode(new Item(Kind.NONE, null, "(empty)", 0)));
        model.nodeStructureChanged(n);
        restoreUnder(n, open);
    }

    private List<DefaultMutableTreeNode> listDir(File dir) {
        File[] fs = dir.listFiles();
        List<DefaultMutableTreeNode> out = new ArrayList<>();
        if (fs == null) return out;
        Arrays.sort(fs, (a, b) -> {
            if (a.isDirectory() != b.isDirectory()) return a.isDirectory() ? -1 : 1;
            return a.getName().compareToIgnoreCase(b.getName());
        });
        for (File f : fs) {
            if (f.isHidden() || f.getName().startsWith(".")) continue;
            Kind k = kindOf(f);
            if (k == Kind.FILE && f.getName().endsWith(".class")) continue;
            Item it = new Item(k, f, f.getName(), 0);
            DefaultMutableTreeNode c = new DefaultMutableTreeNode(it);
            if (k == Kind.PLI) {
                it.main = isMain(f);
                c.add(placeholder());
            } else if (k == Kind.DIR || k == Kind.JAR) {
                c.add(placeholder());
            }
            out.add(c);
        }
        return out;
    }

    static Kind kindOf(File f) {
        if (f.isDirectory()) return Kind.DIR;
        String n = f.getName().toLowerCase(Locale.ROOT);
        if (n.endsWith(".pli") || n.endsWith(".pl1")) return Kind.PLI;
        if (n.endsWith(".deps")) return Kind.DEPS;
        if (n.endsWith(".jar")) return Kind.JAR;
        if (n.endsWith(".inc") || n.endsWith(".cpy") || n.endsWith(".txt") || n.endsWith(".dat") || n.endsWith(".in")
                || n.endsWith(".out") || n.endsWith(".csv") || n.endsWith(".md") || n.endsWith(".tmp")) return Kind.TEXT;
        return Kind.FILE;
    }

    private static boolean isFileKind(Kind k) {
        return k == Kind.PLI || k == Kind.DEPS || k == Kind.JAR || k == Kind.TEXT || k == Kind.FILE;
    }

    // ================================================================ outline

    private static final Pattern PROC = Pattern.compile(
            "([A-Za-z_#@$][A-Za-z0-9_#@$]*)\\s*:\\s*(PROC|PROCEDURE|ENTRY)\\b([^;]*)", Pattern.CASE_INSENSITIVE);
    private static final Pattern END = Pattern.compile("\\bEND\\s+([A-Za-z_#@$][A-Za-z0-9_#@$]*)\\s*;", Pattern.CASE_INSENSITIVE);
    private static final Pattern MAIN = Pattern.compile("OPTIONS\\s*\\([^)]*\\bMAIN\\b", Pattern.CASE_INSENSITIVE);

    private final Map<String, Object[]> mainCache = new HashMap<>();

    /** the file has a procedure with OPTIONS(MAIN) (cached by modification time) */
    private boolean isMain(File f) {
        long t = f.lastModified();
        Object[] c = mainCache.get(f.getPath());
        if (c != null && (Long) c[0] == t) return (Boolean) c[1];
        boolean m = false;
        String text = read(f);
        if (text != null) m = MAIN.matcher(blank(text)).find();
        mainCache.put(f.getPath(), new Object[] {t, m});
        return m;
    }

    private String read(File f) {
        if (f.equals(host.currentFile())) return host.currentText();
        try {
            if (f.length() > 4_000_000) return null;
            return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
        } catch (IOException e) {
            return null;
        }
    }

    /** comments and strings replaced by spaces (line breaks kept), so they do not look like code */
    static String blank(String s) {
        StringBuilder b = new StringBuilder(s);
        int i = 0, n = s.length();
        while (i < n) {
            char c = s.charAt(i);
            if (c == '/' && i + 1 < n && s.charAt(i + 1) == '*') {
                int e = s.indexOf("*/", i + 2);
                e = e < 0 ? n : e + 2;
                for (int k = i; k < e; k++) if (b.charAt(k) != '\n') b.setCharAt(k, ' ');
                i = e;
            } else if (c == '\'' || c == '"') {
                int k = i + 1;
                while (k < n) {
                    if (s.charAt(k) == c) {
                        if (k + 1 < n && s.charAt(k + 1) == c) k += 2;
                        else break;
                    } else {
                        k++;
                    }
                }
                for (int x = i + 1; x < Math.min(k, n); x++) if (b.charAt(x) != '\n') b.setCharAt(x, ' ');
                i = k + 1;
            } else {
                i++;
            }
        }
        return b.toString();
    }

    /** the procedures (and entry points) of a source file, nested as they are in the text */
    private List<DefaultMutableTreeNode> outline(File f) {
        List<DefaultMutableTreeNode> out = new ArrayList<>();
        String text = read(f);
        if (text == null) return out;
        String s = blank(text);
        int[] lineStarts = lineStarts(s);
        // events in text order: a PROC/ENTRY statement, or END name;
        List<Object[]> ev = new ArrayList<>();
        Matcher m = PROC.matcher(s);
        while (m.find()) {
            // the label must start a statement: only blanks, ';', ':' or labels before it on the way back
            if (!statementStart(s, m.start())) continue;
            ev.add(new Object[] {m.start(), m.group(1).toUpperCase(Locale.ROOT), m.group(2).toUpperCase(Locale.ROOT), m.group(3)});
        }
        m = END.matcher(s);
        while (m.find()) ev.add(new Object[] {m.start(), m.group(1).toUpperCase(Locale.ROOT), "END", null});
        ev.sort(Comparator.comparingInt(a -> (Integer) a[0]));
        Deque<Object[]> stack = new ArrayDeque<>(); // {name, node}
        for (Object[] e : ev) {
            String name = (String) e[1], what = (String) e[2];
            int line = lineOf(lineStarts, (Integer) e[0]);
            if (what.equals("END")) {
                boolean found = false;
                for (Object[] x : stack) if (x[0].equals(name)) found = true;
                if (found) while (!stack.isEmpty()) if (stack.pop()[0].equals(name)) break;
                continue;
            }
            boolean entry = what.equals("ENTRY");
            String tail = ((String) e[3]).replaceAll("\\s+", " ").trim();
            Item it = new Item(entry ? Kind.ENTRY : Kind.PROC, f, name, line);
            it.main = MAIN.matcher(tail).find();
            DefaultMutableTreeNode node = new DefaultMutableTreeNode(it);
            if (stack.isEmpty()) out.add(node);
            else ((DefaultMutableTreeNode) stack.peek()[1]).add(node);
            if (!entry) stack.push(new Object[] {name, node});
        }
        return out;
    }

    private static boolean statementStart(String s, int at) {
        int i = at - 1;
        while (i >= 0) {
            char c = s.charAt(i);
            if (Character.isWhitespace(c)) {
                i--;
                continue;
            }
            if (c == ';') return true;
            if (c == ':') { // another label: skip it
                i--;
                while (i >= 0 && Character.isWhitespace(s.charAt(i))) i--;
                while (i >= 0 && (Character.isLetterOrDigit(s.charAt(i)) || "_#@$".indexOf(s.charAt(i)) >= 0)) i--;
                continue;
            }
            if (c == ')') { // a condition prefix (NOSIZE):
                int k = s.lastIndexOf('(', i);
                if (k < 0) return false;
                i = k - 1;
                continue;
            }
            return false;
        }
        return true;
    }

    private static int[] lineStarts(String s) {
        List<Integer> l = new ArrayList<>();
        l.add(0);
        for (int i = 0; i < s.length(); i++) if (s.charAt(i) == '\n') l.add(i + 1);
        int[] a = new int[l.size()];
        for (int i = 0; i < a.length; i++) a[i] = l.get(i);
        return a;
    }

    private static int lineOf(int[] starts, int off) {
        int k = Arrays.binarySearch(starts, off);
        return (k >= 0 ? k : -k - 2) + 1;
    }

    // ================================================================ expansion state

    private static Item item(DefaultMutableTreeNode n) {
        return n.getUserObject() instanceof Item ? (Item) n.getUserObject() : null;
    }

    private List<DefaultMutableTreeNode> nodes() {
        List<DefaultMutableTreeNode> out = new ArrayList<>();
        Enumeration<TreeNode> e = top.preorderEnumeration();
        while (e.hasMoreElements()) out.add((DefaultMutableTreeNode) e.nextElement());
        return out;
    }

    private Set<String> expandedKeys() {
        Set<String> s = new LinkedHashSet<>();
        Enumeration<TreePath> e = tree.getExpandedDescendants(new TreePath(top));
        if (e != null) while (e.hasMoreElements()) {
            Item it = item((DefaultMutableTreeNode) e.nextElement().getLastPathComponent());
            if (it != null) s.add(it.key());
        }
        return s;
    }

    private void restore(Set<String> open, String sel) {
        restoreUnder(top, open);
        if (sel != null) for (DefaultMutableTreeNode n : nodes()) {
            Item it = item(n);
            if (it != null && it.key().equals(sel)) {
                tree.setSelectionPath(new TreePath(n.getPath()));
                break;
            }
        }
    }

    /** expand the nodes under n whose keys were expanded (loading them on the way) */
    private void restoreUnder(DefaultMutableTreeNode n, Set<String> open) {
        for (int i = 0; i < n.getChildCount(); i++) {
            DefaultMutableTreeNode c = (DefaultMutableTreeNode) n.getChildAt(i);
            Item it = item(c);
            if (it != null && open.contains(it.key())) {
                tree.expandPath(new TreePath(c.getPath()));
                restoreUnder(c, open);
            }
        }
    }

    private void expandItem(Kind k, File f, String name) {
        for (DefaultMutableTreeNode n : nodes()) {
            Item it = item(n);
            if (it != null && it.kind == k && Objects.equals(it.file, f) && (name == null || it.name.equals(name))) {
                tree.expandPath(new TreePath(n.getPath()));
                return;
            }
        }
    }

    /** expand the folders down to f and select it */
    void reveal(File f) {
        if (root == null || !isUnder(f, root)) return;
        Path rel = root.toPath().toAbsolutePath().normalize().relativize(f.toPath().toAbsolutePath().normalize());
        DefaultMutableTreeNode n = null;
        for (int i = 0; i < top.getChildCount(); i++) {
            Item it = item((DefaultMutableTreeNode) top.getChildAt(i));
            if (it != null && it.kind == Kind.ROOT) n = (DefaultMutableTreeNode) top.getChildAt(i);
        }
        if (n == null) return;
        File cur = root;
        for (Path part : rel) {
            tree.expandPath(new TreePath(n.getPath()));
            cur = new File(cur, part.toString());
            DefaultMutableTreeNode next = null;
            for (int i = 0; i < n.getChildCount(); i++) {
                Item it = item((DefaultMutableTreeNode) n.getChildAt(i));
                if (it != null && cur.equals(it.file)) next = (DefaultMutableTreeNode) n.getChildAt(i);
            }
            if (next == null) return;
            n = next;
        }
        TreePath p = new TreePath(n.getPath());
        tree.setSelectionPath(p);
        tree.scrollPathToVisible(p);
    }

    static boolean isUnder(File f, File dir) {
        Path a = f.toPath().toAbsolutePath().normalize(), d = dir.toPath().toAbsolutePath().normalize();
        return a.startsWith(d);
    }

    /** the root folder, the expanded folders and the expanded sources: when it changes, the tree is redrawn */
    private String signature() {
        StringBuilder sb = new StringBuilder();
        for (DefaultMutableTreeNode n : nodes()) {
            Item it = item(n);
            if (it == null || it.file == null) continue;
            boolean expanded = tree.isExpanded(new TreePath(n.getPath()));
            if (it.kind == Kind.ROOT || (it.kind == Kind.DIR || it.kind == Kind.DEP && it.depKind == Kind.DIR) && expanded) {
                File[] fs = it.file.listFiles();
                sb.append(it.file).append(':');
                if (fs != null) {
                    Arrays.sort(fs);
                    for (File f : fs) sb.append(f.getName()).append(f.isDirectory() ? "/" : "").append(',');
                }
                sb.append('\n');
            } else if ((it.kind == Kind.PLI || it.kind == Kind.DEP) && !it.file.equals(host.currentFile())) {
                sb.append(it.file).append('@').append(it.file.lastModified()).append('\n');
            }
        }
        return sb.toString();
    }

    // ================================================================ actions

    private DefaultMutableTreeNode selected() {
        TreePath p = tree.getSelectionPath();
        return p == null ? null : (DefaultMutableTreeNode) p.getLastPathComponent();
    }

    private Item selectedItem() {
        DefaultMutableTreeNode n = selected();
        return n == null ? null : item(n);
    }

    private void activate(DefaultMutableTreeNode n) {
        Item it = item(n);
        if (it == null) return;
        switch (it.kind) {
            case PLI: case DEPS: case TEXT:
                host.open(it.file, 0);
                break;
            case PROC: case ENTRY:
                host.open(it.file, it.line);
                break;
            case DEP:
                if (it.depKind == Kind.PLI) host.open(it.file, 0);
                else toggle(n);
                break;
            case FILE:
                if (isText(it.file)) host.open(it.file, 0);
                else host.status(it.file.getName() + " is not a text file");
                break;
            case DEPGROUP:
                host.editDeps();
                break;
            default:
                toggle(n);
        }
    }

    private void toggle(DefaultMutableTreeNode n) {
        TreePath p = new TreePath(n.getPath());
        if (tree.isExpanded(p)) tree.collapsePath(p);
        else tree.expandPath(p);
    }

    static boolean isText(File f) {
        if (f.length() > 2_000_000) return false;
        try {
            byte[] b = Files.readAllBytes(f.toPath());
            for (int i = 0; i < Math.min(b.length, 8192); i++) if (b[i] == 0) return false;
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    private void popup(MouseEvent e) {
        if (!e.isPopupTrigger()) return;
        TreePath p = tree.getPathForLocation(e.getX(), e.getY());
        JPopupMenu menu = new JPopupMenu();
        if (p == null) {
            if (root != null) {
                menu.add(mi("New PL/I File…", () -> newFile(root)));
                menu.add(mi("New Folder…", () -> newFolder(root)));
            }
            menu.add(mi("Choose Project Folder…", this::chooseRoot));
            menu.add(mi("Refresh", this::refresh));
            menu.show(tree, e.getX(), e.getY());
            return;
        }
        tree.setSelectionPath(p);
        DefaultMutableTreeNode n = (DefaultMutableTreeNode) p.getLastPathComponent();
        Item it = item(n);
        if (it == null || it.kind == Kind.NONE) return;
        File cur = host.currentFile();
        switch (it.kind) {
            case ROOT:
            case DIR:
                menu.add(mi("New PL/I File…", () -> newFile(it.file)));
                menu.add(mi("New Folder…", () -> newFolder(it.file)));
                menu.addSeparator();
                if (it.kind == Kind.DIR) menu.add(mi("Set as Project Folder", () -> setRoot(it.file)));
                else if (it.file.getParentFile() != null) menu.add(mi("Go Up to " + it.file.getParentFile().getName(), () -> setRoot(it.file.getParentFile())));
                addDepItem(menu, it.file, cur);
                menu.addSeparator();
                if (it.kind == Kind.DIR) {
                    menu.add(mi("Rename…", () -> rename(it.file)));
                    menu.add(mi("Delete…", () -> delete(it.file)));
                }
                menu.add(mi("Copy Path", () -> copy(it.file.getPath())));
                menu.add(mi("Refresh", this::refresh));
                break;
            case PLI:
                menu.add(mi("Open", () -> host.open(it.file, 0)));
                if (it.main) menu.add(mi("Run", () -> host.run(it.file)));
                addDepItem(menu, it.file, cur);
                menu.addSeparator();
                menu.add(mi("Rename…", () -> rename(it.file)));
                menu.add(mi("Delete…", () -> delete(it.file)));
                menu.add(mi("Copy Path", () -> copy(it.file.getPath())));
                break;
            case JAR:
                addDepItem(menu, it.file, cur);
                menu.addSeparator();
                menu.add(mi("Rename…", () -> rename(it.file)));
                menu.add(mi("Delete…", () -> delete(it.file)));
                menu.add(mi("Copy Path", () -> copy(it.file.getPath())));
                break;
            case DEPS: case TEXT: case FILE:
                menu.add(mi("Open", () -> activate(n)));
                menu.addSeparator();
                menu.add(mi("Rename…", () -> rename(it.file)));
                menu.add(mi("Delete…", () -> delete(it.file)));
                menu.add(mi("Copy Path", () -> copy(it.file.getPath())));
                break;
            case PROC: case ENTRY:
                menu.add(mi("Go To", () -> host.open(it.file, it.line)));
                if (it.main && it.kind == Kind.PROC) menu.add(mi("Run", () -> host.run(it.file)));
                break;
            case DEPGROUP:
                menu.add(mi("Edit Dependencies…", host::editDeps));
                break;
            case DEP:
                if (it.depKind == Kind.PLI) menu.add(mi("Open", () -> host.open(it.file, 0)));
                menu.add(mi("Remove from Dependencies", () -> host.removeDep(it.file.toPath())));
                menu.add(mi("Edit Dependencies…", host::editDeps));
                menu.add(mi("Copy Path", () -> copy(it.file.getPath())));
                break;
            case NAME:
                menu.add(mi("Copy Name", () -> copy(it.name)));
                break;
            default:
                return;
        }
        menu.show(tree, e.getX(), e.getY());
    }

    private void addDepItem(JPopupMenu menu, File f, File cur) {
        Path p = f.toPath().toAbsolutePath().normalize();
        if (cur != null && p.equals(cur.toPath().toAbsolutePath().normalize())) return;
        boolean has = host.deps().contains(p) || host.javaPath().contains(p);
        JMenuItem m = mi(has ? "Remove from Dependencies" : "Add as Dependency" + (cur != null ? " of " + cur.getName() : ""),
                () -> {
                    if (has) host.removeDep(p);
                    else host.addDep(p);
                });
        menu.add(m);
    }

    private void chooseRoot() {
        JFileChooser fc = new JFileChooser(root);
        fc.setDialogTitle("Choose the project folder");
        fc.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
        if (fc.showOpenDialog(this) != JFileChooser.APPROVE_OPTION) return;
        setRoot(fc.getSelectedFile());
    }

    private void newFile(File dir) {
        if (dir == null) return;
        JTextField name = new JTextField("newprog.pli", 20);
        JComboBox<String> type = new JComboBox<>(new String[] {"Main program (OPTIONS(MAIN))", "External procedure"});
        JPanel p = new JPanel(new GridLayout(0, 1, 0, 4));
        p.add(new JLabel("File name, in " + dir.getName() + ":"));
        p.add(name);
        p.add(type);
        SwingUtilities.invokeLater(() -> {
            name.requestFocusInWindow();
            name.select(0, name.getText().lastIndexOf('.'));
        });
        if (JOptionPane.showConfirmDialog(this, p, "New PL/I File", JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE)
                != JOptionPane.OK_OPTION) return;
        String n = name.getText().trim();
        if (n.isEmpty()) return;
        if (!n.contains(".")) n += ".pli";
        File f = new File(dir, n);
        if (f.exists()) {
            JOptionPane.showMessageDialog(this, f.getName() + " already exists.", "New PL/I File", JOptionPane.ERROR_MESSAGE);
            return;
        }
        String base = n.substring(0, n.lastIndexOf('.')).toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9_#@$]", "_");
        if (base.isEmpty() || Character.isDigit(base.charAt(0))) base = "P" + base;
        String text = type.getSelectedIndex() == 0
                ? base + ": PROCEDURE OPTIONS(MAIN);\n\n   PUT SKIP LIST('" + base + "');\n\nEND " + base + ";\n"
                : "/* an external procedure: other programs call it as " + base + " */\n" + base
                        + ": PROCEDURE(X) RETURNS(FIXED BIN(31));\n   DCL X FIXED BIN(31);\n\n   RETURN(X);\nEND " + base + ";\n";
        try {
            Files.writeString(f.toPath(), text, StandardCharsets.UTF_8);
        } catch (IOException e) {
            JOptionPane.showMessageDialog(this, "Cannot create " + f + ": " + e.getMessage(), "New PL/I File", JOptionPane.ERROR_MESSAGE);
            return;
        }
        refresh();
        reveal(f);
        host.open(f, 0);
    }

    private void newFolder(File dir) {
        String n = JOptionPane.showInputDialog(this, "Folder name, in " + dir.getName() + ":", "New Folder", JOptionPane.PLAIN_MESSAGE);
        if (n == null || n.isBlank()) return;
        File f = new File(dir, n.trim());
        if (!f.mkdirs()) {
            JOptionPane.showMessageDialog(this, "Cannot create " + f, "New Folder", JOptionPane.ERROR_MESSAGE);
            return;
        }
        refresh();
        reveal(f);
    }

    private void rename(File f) {
        String n = (String) JOptionPane.showInputDialog(this, "New name for " + f.getName() + ":", "Rename",
                JOptionPane.PLAIN_MESSAGE, null, null, f.getName());
        if (n == null || n.isBlank() || n.trim().equals(f.getName())) return;
        File to = new File(f.getParentFile(), n.trim());
        if (to.exists()) {
            JOptionPane.showMessageDialog(this, to.getName() + " already exists.", "Rename", JOptionPane.ERROR_MESSAGE);
            return;
        }
        try {
            Files.move(f.toPath(), to.toPath());
            // a program's dependencies go with it
            if (kindOf(to) == Kind.PLI) {
                Path d = Deps.fileFor(f.toPath());
                Path dt = Deps.fileFor(to.toPath());
                if (Files.isRegularFile(d) && !Files.exists(dt)) Files.move(d, dt);
            }
        } catch (IOException e) {
            JOptionPane.showMessageDialog(this, "Cannot rename " + f.getName() + ": " + e.getMessage(), "Rename",
                    JOptionPane.ERROR_MESSAGE);
            return;
        }
        host.renamed(f, to);
        refresh();
        reveal(to);
        host.status("Renamed " + f.getName() + " to " + to.getName());
    }

    private void delete(File f) {
        String what;
        if (f.isDirectory()) {
            long[] count = {0};
            try (var s = Files.walk(f.toPath())) {
                s.forEach(x -> {
                    if (Files.isRegularFile(x)) count[0]++;
                });
            } catch (IOException e) {
                count[0] = -1;
            }
            what = "the folder " + f.getName() + (count[0] > 0 ? " and the " + count[0] + " file" + (count[0] == 1 ? "" : "s")
                    + " in it" : "");
        } else {
            what = f.getName();
        }
        int r = JOptionPane.showConfirmDialog(this, "Delete " + what + "?\nThis cannot be undone.", "Delete",
                JOptionPane.OK_CANCEL_OPTION, JOptionPane.WARNING_MESSAGE);
        if (r != JOptionPane.OK_OPTION) return;
        try {
            if (f.isDirectory()) {
                try (var s = Files.walk(f.toPath())) {
                    List<Path> all = new ArrayList<>();
                    s.forEach(all::add);
                    Collections.reverse(all);
                    for (Path x : all) Files.delete(x);
                }
            } else {
                Files.delete(f.toPath());
            }
        } catch (IOException e) {
            JOptionPane.showMessageDialog(this, "Cannot delete " + f.getName() + ": " + e.getMessage(), "Delete",
                    JOptionPane.ERROR_MESSAGE);
        }
        host.deleted(f);
        refresh();
        host.status("Deleted " + f.getName());
    }

    private void copy(String s) {
        Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(s), null);
        host.status("Copied " + s);
    }

    private static JMenuItem mi(String text, Runnable r) {
        JMenuItem m = new JMenuItem(text);
        m.addActionListener(e -> r.run());
        return m;
    }

    private static JButton small(String text, String tip, Runnable r) {
        JButton b = new JButton(text);
        b.setToolTipText(tip);
        b.setMargin(new Insets(0, 4, 0, 4));
        b.putClientProperty("JComponent.sizeVariant", "small");
        b.updateUI();
        b.setFocusable(false);
        b.addActionListener(e -> r.run());
        return b;
    }

    private static Action act(Runnable r) {
        return new AbstractAction() {
            public void actionPerformed(java.awt.event.ActionEvent e) { r.run(); }
        };
    }

    // ================================================================ drawing

    private final class Renderer extends DefaultTreeCellRenderer {
        @Override
        public Component getTreeCellRendererComponent(JTree t, Object value, boolean sel, boolean exp, boolean leaf, int row,
                                                      boolean focus) {
            super.getTreeCellRendererComponent(t, value, sel, exp, leaf, row, focus);
            Item it = item((DefaultMutableTreeNode) value);
            setToolTipText(null);
            if (it == null) return this;
            Font f = t.getFont();
            File cur = host.currentFile();
            boolean current = cur != null && it.file != null && (it.kind == Kind.PLI || it.kind == Kind.DEP) && it.file.equals(cur);
            String text = it.name;
            Color fg = null;
            switch (it.kind) {
                case PROC:
                    text = it.name + (it.main ? "  (main)" : "");
                    setToolTipText("line " + it.line + (it.main ? ": OPTIONS(MAIN)" : ""));
                    break;
                case ENTRY:
                    text = it.name + "  (entry)";
                    setToolTipText("line " + it.line);
                    break;
                case DEP:
                    if (it.depKind == Kind.NONE) fg = Theme.c().bad;
                    setToolTipText(it.file.getPath() + (it.depKind == Kind.NONE ? " (missing)" : "")
                            + (it.java ? " (on the Java class path)" : ""));
                    break;
                case NONE:
                    fg = Theme.c().textDim;
                    break;
                case PLI:
                    if (it.main) setToolTipText("a main program: right-click to run it");
                    break;
                default:
                    if (it.file != null) setToolTipText(it.file.getPath());
            }
            setText(text);
            setFont(current ? f.deriveFont(Font.BOLD) : it.kind == Kind.DEPGROUP ? f.deriveFont(Font.ITALIC) : f);
            if (fg != null && !sel) setForeground(fg);
            setIcon(new Glyph(it.kind == Kind.DEP ? it.depKind : it.kind, it.main, exp));
            return this;
        }
    }

    /** a small drawn icon for each kind of node */
    private static final class Glyph implements Icon {
        private final Kind kind;
        private final boolean main, open;

        Glyph(Kind kind, boolean main, boolean open) {
            this.kind = kind;
            this.main = main;
            this.open = open;
        }

        public int getIconWidth() { return 16; }

        public int getIconHeight() { return 16; }

        public void paintIcon(Component c, Graphics g0, int x, int y) {
            Graphics2D g = (Graphics2D) g0.create();
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.translate(x, y);
            switch (kind) {
                case ROOT:
                case DIR:
                    g.setColor(kind == Kind.ROOT ? new Color(0x5C6BC0) : new Color(0xE0A82E));
                    g.fillRoundRect(1, 3, 6, 3, 2, 2);
                    g.fillRoundRect(1, 4, 14, 10, 3, 3);
                    if (open) {
                        g.setColor(new Color(255, 255, 255, 110));
                        g.fillRect(2, 7, 12, 2);
                    }
                    break;
                case PLI:
                    page(g, main ? new Color(0x2E7D32) : new Color(0x1E63B5));
                    g.setColor(Color.WHITE);
                    if (main) {
                        g.fillPolygon(new int[] {6, 11, 6}, new int[] {5, 8, 11}, 3);
                    } else {
                        g.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 8));
                        g.drawString("P", 5, 11);
                    }
                    break;
                case DEPS:
                    page(g, new Color(0x8E44AD));
                    g.setColor(Color.WHITE);
                    g.fillRect(5, 5, 6, 1);
                    g.fillRect(5, 8, 6, 1);
                    g.fillRect(5, 11, 4, 1);
                    break;
                case JAR:
                    g.setColor(new Color(0x8D6E63));
                    g.fillRoundRect(3, 4, 10, 11, 3, 3);
                    g.setColor(new Color(0x5D4037));
                    g.fillRect(4, 1, 8, 3);
                    break;
                case TEXT:
                case FILE:
                    page(g, kind == Kind.TEXT ? new Color(0x90A4AE) : new Color(0xB0BEC5));
                    break;
                case PROC:
                case ENTRY:
                    g.setColor(main ? new Color(0x2E7D32) : kind == Kind.ENTRY ? new Color(0x00897B) : new Color(0xEF6C00));
                    g.fillOval(3, 3, 10, 10);
                    g.setColor(Color.WHITE);
                    g.setFont(new Font(Font.SERIF, Font.BOLD | Font.ITALIC, 10));
                    g.drawString(kind == Kind.ENTRY ? "e" : "f", 6, 12);
                    break;
                case DEPGROUP:
                    g.setColor(new Color(0x8E44AD));
                    g.setStroke(new BasicStroke(1.6f));
                    g.drawOval(1, 5, 7, 6);
                    g.drawOval(7, 5, 7, 6);
                    break;
                case NAME:
                    g.setColor(new Color(0xEF6C00));
                    g.fillOval(5, 5, 6, 6);
                    break;
                default:
                    g.setColor(new Color(0xC62828));
                    g.drawLine(4, 4, 12, 12);
                    g.drawLine(12, 4, 4, 12);
            }
            g.dispose();
        }

        private static void page(Graphics2D g, Color c) {
            g.setColor(c);
            g.fillPolygon(new int[] {3, 10, 13, 13, 3}, new int[] {1, 1, 4, 15, 15}, 5);
            g.setColor(c.darker());
            g.fillPolygon(new int[] {10, 13, 10}, new int[] {1, 4, 4}, 3);
        }
    }
}
