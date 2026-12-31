package pli.runtime;

import java.io.*;
import java.lang.reflect.InvocationTargetException;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Run-time support library for programs produced by the PL/I compiler. */
public final class RT {
    private RT() {}

    static final int TAB = 24;
    static final int DIV_SCALE = 15;

    static PrintStream out = new PrintStream(new FileOutputStream(FileDescriptor.out), true);
    static Class<?> prog;
    static String mainName = "MAIN";
    private static Reader stdin;

    /** An established ON-unit: method $onunit(id) of the class of the block that set it up. */
    static final class Unit {
        final Class<?> cls;
        final int id;

        Unit(Class<?> cls, int id) {
            this.cls = cls;
            this.id = id;
        }
    }

    /** ON-units established in the current task; an attached task starts with a copy of its parent's. */
    static final InheritableThreadLocal<Map<String, Unit>> onUnits = new InheritableThreadLocal<>() {
        @Override
        protected Map<String, Unit> initialValue() { return new HashMap<>(); }

        @Override
        protected Map<String, Unit> childValue(Map<String, Unit> parent) { return new HashMap<>(parent); }
    };
    static final ThreadLocal<Set<String>> activeConditions = ThreadLocal.withInitial(HashSet::new);
    /** the task running on the current thread (null on the main thread) */
    static final ThreadLocal<Task> currentTask = new ThreadLocal<>();
    /** serialises whole PUT statements when the program uses tasks */
    static final java.util.concurrent.locks.ReentrantLock OUT = new java.util.concurrent.locks.ReentrantLock();
    static volatile boolean taskFailed = false;

    // ------------------------------------------------------------------ driver

    /** the program runs under the IDE's debugger */
    static final boolean DEBUGGED = Boolean.getBoolean("pli.debug");

    static {
        // the IDE's debugger calls Dbg while the program is stopped: it must be loaded
        if (DEBUGGED) Dbg.init();
    }

    /**
     * S = S || e in a loop that keeps S in a StringBuilder: append e if S stays within its maximum
     * length max. False (nothing appended) if it would not, or under the debugger (which shows S
     * itself): then the compiled code makes the assignment as usual.
     */
    public static boolean appendFits(StringBuilder sb, String e, int max) {
        if (DEBUGGED || sb.length() + e.length() > max) return false;
        sb.append(e);
        return true;
    }

    /**
     * The same, with STRINGSIZE disabled: what does not fit is cut off, as the assignment would
     * (see fitVar). False only under the debugger.
     */
    public static boolean appendCut(StringBuilder sb, String e, int max) {
        if (DEBUGGED) return false;
        int room = max - sb.length();
        if (e.length() <= room) sb.append(e);
        else if (room > 0) sb.append(e, 0, room);
        return true;
    }

    /** the program's arguments (the MAIN procedure's parameter gets them, separated by blanks) */
    static String[] mainArgs = new String[0];

    public static String mainParm() { return String.join(" ", mainArgs); }

    /** DEFAULT(EBCDIC) and DEFAULT(HEXADEC), as the main procedure was compiled: "EBCDIC=37,HEXADEC", "ASCII", ... */
    public static void dataOptions(String opts) {
        for (String o : opts.split(",")) {
            if (o.startsWith("EBCDIC=")) {
                CharMap.setRep(CharMap.codePage(Integer.parseInt(o.substring(7))));
                CharMap.repPage = Integer.parseInt(o.substring(7));
            }
            else if (o.equals("ASCII")) CharMap.setRep(CharMap.ASCII);
            else if (o.equals("HEXADEC")) PFile.hexadec = true;
        }
    }

    public static void start(Class<?> cls, String name, String[] args) {
        mainThread = Thread.currentThread();
        mainArgs = args == null ? new String[0] : args;
        prog = cls;
        mainName = name;
        LfStream.install(true); // messages end lines with '\n' on Windows too
        out = new LfStream(new BufferedOutputStream(new FileOutputStream(FileDescriptor.out), 1 << 16),
                false, StandardCharsets.UTF_8);
        // Java methods the program calls (OPTIONS(JAVA)) print through the same buffer, so in order
        System.setOut(out);
        // flush buffered output regularly so it appears while the program runs (e.g. in an IDE console)
        Thread flusher = new Thread(() -> {
            while (true) {
                try {
                    Thread.sleep(100);
                } catch (InterruptedException e) {
                    return;
                }
                out.flush();
            }
        }, "pli-flush");
        flusher.setDaemon(true);
        flusher.start();
        int rc = 0;
        try {
            initUnits(cls);
            cls.getMethod("$main").invoke(null);
        } catch (RuntimeException e) {
            rc = report(e);
        } catch (InvocationTargetException e) {
            rc = report(e.getCause());
        } catch (ExceptionInInitializerError e) {
            rc = report(e.getCause());
        } catch (ReflectiveOperationException | LinkageError e) {
            finish();
            System.err.println("internal error: cannot start program: " + e);
            rc = 99;
        }
        ended = true; // callbacks that come later do not run
        rc = closeAll(rc);
        if (rc == 0 && taskFailed) rc = 3;
        if (rc == 0) rc = RTX.retcode;
        // the program ends with its main procedure, even if Java threads (Swing's) would keep it going
        if (rc != 0 || callbacksMade) System.exit(rc);
    }

    // ------------------------------------------------------------------ callbacks (Java calling PL/I)

    static volatile Thread mainThread;
    /** a PL/I procedure has been given to Java as an interface (pli.runtime.Callback) */
    static volatile boolean callbacksMade;
    /** the main procedure has ended */
    static volatile boolean ended;
    /** the result of a callback that did not run */
    static final Object NO_RESULT = new Object();
    /** callbacks running on this thread from Java code (not started by PL/I) */
    private static final ThreadLocal<int[]> callbackDepth = ThreadLocal.withInitial(() -> new int[1]);

    /**
     * A callback. On a thread that is running PL/I (it called the Java method that calls back), it is an
     * ordinary call: ON-units established by its callers apply, and a condition or GO TO goes back through
     * the Java code. On another thread (Swing's, a timer's, ...) it starts as a task does, with no ON-units;
     * a condition it does not handle, or STOP, ends the program.
     */
    static Object runCallback(Callback cb, Object[] args, java.lang.reflect.Method m) {
        if (ended) return NO_RESULT;
        int[] depth = callbackDepth.get();
        Thread t = Thread.currentThread();
        if (t == mainThread || currentTask.get() != null || depth[0] > 0) {
            depth[0]++;
            try {
                return cb.call(args);
            } finally {
                depth[0]--;
            }
        }
        Map<String, Unit> units = onUnits.get();
        Set<String> active = activeConditions.get();
        java.util.ArrayDeque<CondInfo> stack = condStack.get();
        onUnits.set(new HashMap<>());
        activeConditions.set(new HashSet<>());
        condStack.set(new java.util.ArrayDeque<>());
        depth[0]++;
        try {
            return cb.call(args);
        } catch (Throwable e) {
            putEnd();
            if (ended) return NO_RESULT;
            ended = true;
            int rc = e instanceof StopSignal ? 0 : report(e, "callback " + cb.what());
            if (rc == 0 && !(e instanceof StopSignal)) rc = 3;
            rc = closeAll(rc);
            System.exit(rc);
            return NO_RESULT;
        } finally {
            depth[0]--;
            putEnd();
            onUnits.set(units);
            activeConditions.set(active);
            condStack.set(stack);
        }
    }

    /**
     * Initialise every compilation unit of a linked program first, so that EXTERNAL variables get
     * their INITIAL values and EXTERNAL files their declared attributes before any code runs.
     */
    static void initUnits(Class<?> main) throws ReflectiveOperationException {
        Class<?> list;
        try {
            list = Class.forName("PLI$Units", true, main.getClassLoader());
        } catch (ClassNotFoundException e) {
            return; // a program of one compilation unit
        }
        String names = (String) list.getMethod("units").invoke(null);
        for (String n : names.split(",")) {
            if (n.isEmpty()) continue;
            try {
                Class.forName(n, true, main.getClassLoader());
            } catch (ExceptionInInitializerError e) {
                Throwable c = e.getCause();
                if (c instanceof RuntimeException) throw (RuntimeException) c;
                throw e;
            }
        }
    }

    /** close every open file at the end of the program; returns the exit code */
    /** what runs as the program ends, before its files are closed, with its return code (0: a normal end or STOP) */
    private static final java.util.List<java.util.function.IntConsumer> endHooks = new java.util.concurrent.CopyOnWriteArrayList<>();

    /** run h as the program ends (EXEC SQL: commit or roll back the unit of work) */
    public static void atEnd(java.util.function.IntConsumer h) {
        endHooks.add(h);
    }

    static int closeAll(int rc) {
        for (java.util.function.IntConsumer h : endHooks) {
            endHooks.remove(h);
            try {
                h.accept(rc);
            } catch (RuntimeException e) {
                if (rc == 0) rc = report(e);
            }
        }
        java.util.List<PFile> l;
        synchronized (openFiles) {
            l = new java.util.ArrayList<>(openFiles);
        }
        for (PFile f : l) {
            try {
                f.close();
            } catch (RuntimeException e) {
                if (rc == 0) rc = report(e);
            }
        }
        finish();
        return rc;
    }

    /** end the current SYSPRINT line and flush the terminal output */
    static void finish() {
        OUT.lock();
        try {
            if (SYSPRINT.term && SYSPRINT.col > 0) {
                out.print('\n');
                SYSPRINT.col = 0;
            }
            out.flush();
        } finally {
            OUT.unlock();
        }
    }

    static int report(Throwable t) { return report(t, null); }

    static int report(Throwable t, String task) {
        if (t instanceof StopSignal) return 0;
        OUT.lock();
        try {
            if (task != null && SYSPRINT.col > 0) SYSPRINT.skipAbsorb = true; // the next SKIP is already done
            finish();
            return reportLocked(t, task);
        } finally {
            OUT.unlock();
        }
    }

    /** a class generated from PL/I source (they are in the unnamed package) */
    static boolean isProgramClass(String cn) {
        return cn.indexOf('.') < 0 && !cn.equals("PLI$Units");
    }

    private static int reportLocked(Throwable t, String task) {
        String cond;
        String msg;
        if (t instanceof PLIError) {
            cond = ((PLIError) t).condition;
            msg = t.getMessage();
        } else if (t instanceof GotoSignal) {
            cond = "ERROR";
            msg = "GO TO a label whose block is no longer active";
        } else if (t instanceof StackOverflowError) {
            cond = "STORAGE";
            msg = "recursion too deep (stack overflow)";
        } else if (t instanceof OutOfMemoryError) {
            cond = "STORAGE";
            msg = "out of memory";
        } else if (t instanceof ArrayIndexOutOfBoundsException) {
            cond = "ERROR";
            msg = "a subscript is outside the storage of its array (SUBSCRIPTRANGE is disabled by a condition prefix)";
        } else if (t instanceof ArithmeticException) {
            cond = "ZERODIVIDE";
            msg = t.getMessage();
        } else if (t instanceof NoSuchMethodError || t instanceof NoClassDefFoundError) {
            cond = "ERROR";
            msg = "an external procedure is missing or was compiled with a different ENTRY declaration ("
                    + t.getMessage() + ")";
        } else {
            cond = "ERROR";
            msg = String.valueOf(t);
        }
        StringBuilder sb = new StringBuilder();
        sb.append("PL/I: ").append(cond).append(" condition raised");
        StackTraceElement where = null;
        for (StackTraceElement e : t.getStackTrace()) {
            if (isProgramClass(e.getClassName()) && e.getLineNumber() > 0) {
                where = e;
                break;
            }
        }
        if (where == null) where = trackedFrame(t.getStackTrace());
        if (where != null) {
            String[] src = sourceLine(where.getClassName(), where.getLineNumber());
            String file = src != null ? src[0] : where.getFileName();
            sb.append(" at line ").append(src != null ? src[1] : String.valueOf(where.getLineNumber()));
            if (prog != null && file != null && (!where.getClassName().equals(prog.getName()) || !file.equals(where.getFileName())))
                sb.append(" of ").append(file);
            if (where.getMethodName().equals("<clinit>")) sb.append(" (setting up its STATIC and EXTERNAL variables)");
            else sb.append(" in ").append(procName(where.getMethodName()));
        }
        if (task != null) sb.append(task.startsWith("callback ") ? " (in the " : " (in task ").append(task).append(')');
        if (msg != null && !msg.isEmpty()) sb.append(": ").append(msg);
        System.err.println(sb);
        return 3;
    }

    /**
     * Where a stack without line numbers (CheerpJ) was: its innermost program frame, with the
     * line the program recorded (Conds.at). Null if lines are not tracked.
     */
    static StackTraceElement trackedFrame(StackTraceElement[] stack) {
        Object[] w = Conds.saved();
        if (w == null) return null;
        String cls = ((Class<?>) w[0]).getName();
        for (StackTraceElement e : stack) {
            if (isProgramClass(e.getClassName()) && !e.getMethodName().startsWith("lambda$"))
                return new StackTraceElement(cls, e.getMethodName(), e.getFileName(), (Integer) w[1]);
        }
        return null;
    }

    /** PLIDUMP: a traceback of the active procedures, on standard error */
    static void dump(String title) {
        StringBuilder sb = new StringBuilder("PLIDUMP");
        if (!title.isBlank()) sb.append(": ").append(title.strip());
        StackTraceElement[] stack = new Throwable().getStackTrace();
        StackTraceElement tracked = trackedFrame(stack);
        boolean first = true;
        for (StackTraceElement e : stack) {
            if (!isProgramClass(e.getClassName()) || e.getMethodName().startsWith("lambda$")) continue;
            if (e.getLineNumber() <= 0) {
                // no line numbers: the innermost line is recorded, the callers' are not; the
                // generated methods that are not procedures (main, $conds, ...) are left out,
                // as they are where they have no lines
                if (tracked == null || e.getMethodName().equals("main")
                        || (e.getMethodName().startsWith("$") && !e.getMethodName().equals("$main"))) continue;
                if (first) e = tracked;
            }
            first = false;
            String[] src = e.getLineNumber() > 0 ? sourceLine(e.getClassName(), e.getLineNumber()) : null;
            sb.append("\n  ").append(e.getMethodName().equals("<clinit>") ? "(STATIC setup)" : procName(e.getMethodName()));
            if (e.getLineNumber() > 0) sb.append(", line ").append(src != null ? src[1] : String.valueOf(e.getLineNumber()));
            String file = src != null ? src[0] : e.getFileName();
            if (file != null) sb.append(" of ").append(file);
        }
        synchronized (OUT_LOCK_FOR_DUMP) {
            System.out.flush();
            System.err.println(sb);
            System.err.flush();
        }
    }

    private static final Object OUT_LOCK_FOR_DUMP = new Object();

    private static final Map<String, String> LINE_MAPS = new java.util.concurrent.ConcurrentHashMap<>();

    /**
     * {file, line} of a line of a class's preprocessed source, from the map the compiler stores in
     * the class's $lines method when %INCLUDE (or other preprocessing) moved lines; null if none
     */
    static String[] sourceLine(String cls, int line) {
        if (prog == null || line <= 0) return null;
        String map = LINE_MAPS.computeIfAbsent(cls, c -> {
            try {
                Class<?> k = Class.forName(c, false, prog.getClassLoader());
                return (String) k.getMethod("$lines").invoke(null);
            } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
                return "";
            }
        });
        if (map.isEmpty()) return null;
        String[] best = null;
        int bestStart = 0;
        for (String seg : map.split("\n")) {
            String[] f = seg.split(":", 3);
            int start = Integer.parseInt(f[0]);
            if (start > line) break;
            best = f;
            bestStart = start;
        }
        if (best == null) return null;
        return new String[] {best[2], String.valueOf(Integer.parseInt(best[1]) + line - bestStart)};
    }

    static String procName(String m) {
        if (m.equals("$main")) return "procedure " + mainName;
        if (m.startsWith("$on")) return "ON-unit";
        int k = m.indexOf('$');
        return "procedure " + (k > 0 ? m.substring(0, k) : m);
    }

    public static void stop() {
        throw new StopSignal();
    }

    /** Non-local GO TO: unwinds to the procedure owning the label. */
    public static RuntimeException goTo(int id) {
        return new GotoSignal(id);
    }

    // ------------------------------------------------------------- conditions

    /** ON (id &gt; 0) or REVERT / ON ... SYSTEM (id == 0); cls holds the ON-unit's code */
    public static void onUnit(String cond, int id, Class<?> cls) {
        if (id == 0) onUnits.get().remove(cond);
        else onUnits.get().put(cond, new Unit(cls, id));
    }

    /**
     * Entering a procedure (or ON-unit) with ON or REVERT statements: it gets its own copy of the
     * ON-units; unitsLeave, on every way out, puts back the ones of its caller.
     */
    public static Object unitsEnter() {
        Map<String, Unit> m = onUnits.get();
        onUnits.set(new HashMap<>(m));
        return m;
    }

    @SuppressWarnings("unchecked")
    public static void unitsLeave(Object saved) {
        if (saved != null) onUnits.set((Map<String, Unit>) saved);
    }

    /**
     * REVERT cond: the ON-unit for cond in effect when the block was entered (saved, from unitsEnter) is
     * established again; null: the block was entered with none (the main procedure), so none.
     */
    @SuppressWarnings("unchecked")
    public static void revertUnit(String cond, Object saved) {
        Unit u = saved == null ? null : ((Map<String, Unit>) saved).get(cond);
        if (u == null) onUnits.get().remove(cond);
        else onUnits.get().put(cond, u);
    }

    static boolean hasUnit(String cond) {
        return onUnits.get().containsKey(cond);
    }

    /** what ONCODE, ONCHAR, ONSOURCE and ONLOC return in an ON-unit */
    static final class CondInfo {
        final String cond;
        int code;
        String onsource = "", onchar = "", onloc = "";
        int charPos = -1;
        boolean changed;
        /** ONSUBCODE: more about the condition (the JSON built-ins: the index of the bad byte) */
        long subcode;
        /** ONLINE: the source line the condition was raised at (0: not known); ONAREA: the AREA's name */
        int online;
        String onarea = "";
        /** ONCONDID: the condition of the ON-unit running (ERROR, for the implicit action of another) */
        String handling;
        /** ASSERTION: ONTEXT, ONACTUAL, ONEXPECTED, ONOPERATOR and ONPACKAGE */
        String ontext = "", onactual = "", onexpected = "", onoperator = "", onpackage = "";

        CondInfo(String cond, int code) {
            this.cond = cond;
            this.code = code;
        }
    }

    static final ThreadLocal<java.util.ArrayDeque<CondInfo>> condStack = ThreadLocal.withInitial(java.util.ArrayDeque::new);
    /** set by the code raising a condition, for the ON-unit it runs */
    static final ThreadLocal<CondInfo> pendingInfo = new ThreadLocal<>();

    static CondInfo currentInfo() { return condStack.get().peek(); }

    /** the ONCODE of a condition raised by the run time (or by SIGNAL) */
    static int oncodeOf(String base, String msg, boolean signalled) {
        switch (base) {
            case "ERROR": return signalled ? 9 : 1000;
            case "FINISH": return 4;
            case "NAME": return 10;
            case "RECORD": return 20;
            case "TRANSMIT": return 40;
            case "KEY": return msg != null && msg.contains("already has") ? 52 : signalled ? 50 : 51;
            case "ENDFILE": return 70;
            case "UNDEFINEDFILE": return 80;
            case "ENDPAGE": return 90;
            case "STRINGSIZE": return 150;
            case "OVERFLOW": return 300;
            case "FIXEDOVERFLOW": return 310;
            case "ZERODIVIDE": return 320;
            case "UNDERFLOW": return 330;
            case "SIZE": return 340;
            case "STRINGRANGE": return 350;
            case "AREA": return 360;
            case "STORAGE": return 454;
            case "SUBSCRIPTRANGE": return 520;
            case "CONVERSION": return signalled ? 600 : 612;
            case "ASSERTION": return 430;
            default:
                if (base.startsWith("CONDITION")) return 500;
                if (base.startsWith("CHECK")) return 510;
                return 0;
        }
    }

    /** the procedure the running code belongs to (for ONLOC), skipping ON-units */
    static String location() {
        for (StackTraceElement e : new Throwable().getStackTrace()) {
            if (!isProgramClass(e.getClassName())) continue;
            String m = e.getMethodName();
            if (m.startsWith("$on") || m.equals("<clinit>")) continue;
            if (m.equals("$main")) return mainName;
            int k = m.indexOf('$');
            return k > 0 ? m.substring(0, k) : m;
        }
        return "";
    }

    private static boolean invokeUnit(String cond) {
        CondInfo ci = pendingInfo.get();
        pendingInfo.remove();
        return invokeUnit(cond, ci);
    }

    static boolean invokeUnitPublic(String cond, CondInfo ci) { return invokeUnit(cond, ci); }

    /** record I/O with the EVENT option: the event that the conditions it raises are kept in, until WAIT */
    static final ThreadLocal<Event> ioEvent = new ThreadLocal<>();

    /** thrown to end a record I/O statement whose condition is kept for WAIT */
    static final class IoDeferred extends RuntimeException {
        IoDeferred() { super(null, null, false, false); }
    }

    /**
     * A condition is being raised (handled: an ON-unit will run). It does nothing: the debugger
     * sets a breakpoint here to stop when chosen conditions are raised.
     */
    static void condRaised(String cond, boolean handled) {
        // for the debugger
    }

    private static boolean invokeUnit(String cond, CondInfo ci) {
        Event ev = ioEvent.get();
        if (ev != null) {
            // the I/O statement goes no further; the condition is raised when the event is waited for
            if (ev.ioCond == null) {
                ev.ioCond = cond;
                ev.ioInfo = ci;
            }
            return true;
        }
        Unit u = onUnits.get().get(cond);
        Set<String> active = activeConditions.get();
        condRaised(cond, u != null && !active.contains(cond));
        if (u == null || active.contains(cond)) return false;
        if (ci == null) ci = new CondInfo(baseCond(cond), oncodeOf(baseCond(cond).replaceAll(":.*", ""), null, false));
        if (ci.onloc.isEmpty()) {
            ci.onloc = location();
            ci.online = raisingLine();
        }
        String wasHandling = ci.handling;
        ci.handling = baseCond(cond);
        active.add(cond);
        condStack.get().push(ci);
        Object[] where = Conds.saved(); // the ON-unit records its own lines (when lines are tracked)
        try {
            u.cls.getMethod("$onunit", int.class).invoke(null, u.id);
            Conds.restore(where);
        } catch (InvocationTargetException e) {
            Throwable c = e.getCause();
            if (c instanceof RuntimeException) throw (RuntimeException) c;
            if (c instanceof Error) throw (Error) c;
            throw new RuntimeException(c);
        } catch (ReflectiveOperationException e) {
            throw new RuntimeException(e);
        } finally {
            active.remove(cond);
            condStack.get().pop();
            ci.handling = wasHandling;
        }
        return true;
    }

    /** ONLINE: the source line of the statement running in the program (outside ON-units); 0 if not known */
    static int raisingLine() {
        StackTraceElement[] st = new Throwable().getStackTrace();
        for (StackTraceElement e : st) {
            if (!isProgramClass(e.getClassName()) || e.getLineNumber() <= 0) continue;
            String m = e.getMethodName();
            if (m.startsWith("$on") || m.startsWith("lambda$")) continue;
            String[] src = sourceLine(e.getClassName(), e.getLineNumber());
            try {
                return src != null ? Integer.parseInt(src[1].trim()) : e.getLineNumber();
            } catch (NumberFormatException x) {
                return e.getLineNumber();
            }
        }
        StackTraceElement t = trackedFrame(st);
        if (t == null) return 0;
        String[] src = sourceLine(t.getClassName(), t.getLineNumber());
        try {
            return src != null ? Integer.parseInt(src[1].trim()) : t.getLineNumber();
        } catch (NumberFormatException x) {
            return t.getLineNumber();
        }
    }

    /**
     * Raise a condition. Runs an established ON-unit (which may GO TO out), and returns the
     * exception to throw if control comes back.
     */
    public static RuntimeException signal(String cond, String msg) {
        CondInfo ci = pendingInfo.get();
        pendingInfo.remove();
        Event ev = ioEvent.get();
        if (ev != null) {
            if (ev.ioCond == null || ev.ioMsg == null) {
                ev.ioCond = cond;
                ev.ioMsg = msg == null ? "" : msg;
                ev.ioInfo = ci;
            }
            throw new IoDeferred();
        }
        if (ci == null) ci = new CondInfo(cond, oncodeOf(cond, msg, false));
        boolean handled = invokeUnit(cond, ci);
        if (!handled && !cond.equals("ERROR")) invokeUnit("ERROR", ci); // the implicit action
        else if (handled && errorOnReturn(cond)) invokeUnit("ERROR", ci); // the normal return
        return new PLIError(cond, msg);
    }

    /** the conditions whose ON-unit's normal return raises ERROR (IBM's Language Reference, chapter 16) */
    static boolean errorOnReturn(String cond) {
        switch (cond) {
            case "ZERODIVIDE": case "OVERFLOW": case "SUBSCRIPTRANGE": case "INVALIDOP": case "STORAGE": case "CONVERSION":
                return true;
            default:
                return false;
        }
    }

    /**
     * CONVERSION while converting s: raise it with ONSOURCE s and ONCHAR the character at bad (0-based).
     * If an ON-unit changes ONSOURCE or ONCHAR and returns, the new source is returned, to be converted
     * again; otherwise the condition is an error.
     */
    static String convRetry(String s, int bad, String to) {
        if (Conds.disabled("CONVERSION")) return "0";
        CondInfo ci = new CondInfo("CONVERSION", 612);
        ci.onsource = s;
        ci.charPos = bad < 0 || bad >= s.length() ? 0 : bad;
        ci.onchar = s.isEmpty() ? " " : String.valueOf(s.charAt(ci.charPos));
        String msg = "cannot convert '" + s + "' to " + to;
        if (invokeUnit("CONVERSION", ci)) {
            if (ci.changed) return ci.onsource;
            throw signal("ERROR", msg + " (the CONVERSION ON-unit returned without changing ONSOURCE or ONCHAR)");
        }
        invokeUnit("ERROR", ci);
        throw new PLIError("CONVERSION", msg);
    }

    /** the position of the first character of s that cannot be part of a number */
    static int badNumberChar(String s) {
        String t = s.trim();
        int off = s.indexOf(t.isEmpty() ? " " : t.substring(0, 1));
        for (int i = 0; i < t.length(); i++) {
            char c = t.charAt(i);
            if (!(Character.isDigit(c) || c == '.' || c == '+' || c == '-' || c == 'E' || c == 'e')) return off + i;
        }
        return off + Math.max(t.length() - 1, 0);
    }

    static String baseCond(String cond) {
        if (cond.startsWith("CONDITION")) return cond;
        int k = cond.indexOf(':');
        return k < 0 ? cond : cond.substring(0, k);
    }

    /**
     * Raise CONDITION(name) from library code (such as SQLERROR in pli.db): runs its ON-unit, if one is
     * established, and returns true when the unit returns; false when there is none (nothing is printed:
     * the caller decides what happens then). An ON-unit that does GO TO out does not return.
     */
    public static boolean raiseCondition(String name) {
        String cond = "CONDITION:" + name.toUpperCase(java.util.Locale.ROOT);
        return invokeUnit(cond, new CondInfo(cond, 500));
    }

    /**
     * A failed ASSERT: ASSERTION, with the ONCODE code (431-436). If its ON-unit returns, the program goes on
     * after the ASSERT; with none, a message and ERROR. actual, expected and op are null except for COMPARE.
     */
    public static void assertFail(int code, String what, String text, String actual, String expected, String op, String pkg) {
        CondInfo ci = new CondInfo("ASSERTION", code);
        ci.ontext = text == null ? "" : text;
        ci.onactual = actual == null ? "" : actual;
        ci.onexpected = expected == null ? "" : expected;
        ci.onoperator = op == null ? "" : op;
        ci.onpackage = pkg;
        if (invokeUnit("ASSERTION", ci)) return;
        StringBuilder msg = new StringBuilder(what).append(" failed");
        if (op != null)
            msg.append(": actual ").append(actual == null ? "?" : actual.trim()).append(", expected ")
                    .append(op.equals("EQ") ? "" : op + " ").append(expected == null ? "?" : expected.trim());
        if (text != null) msg.append(op != null ? "; " : ": ").append(text);
        invokeUnit("ERROR", ci);
        throw new PLIError("ASSERTION", msg.toString());
    }

    /** SIGNAL statement. */
    public static void signalStmt(String cond) {
        String base = baseCond(cond);
        PFile f = fileOfKey(cond);
        if (f != null) {
            onfile = f.name;
            onkey = "";
        }
        CondInfo ci = new CondInfo(base, oncodeOf(base, null, true));
        if (invokeUnit(cond, ci)) {
            // as IBM's rule says: after a SIGNAL, the normal return is to the next statement, except for ERROR
            if (!base.equals("ERROR")) return;
            throw new PLIError(base, "SIGNAL " + base);
        }
        if (base.equals("FINISH")) return; // no ON-unit: nothing is done, and the program goes on
        if (cond.startsWith("CONDITION")) {
            // no ON-unit: as in PL/I, a message, and execution goes on
            out.flush();
            String name = cond.replaceFirst("^CONDITION\\W*", "").replaceAll("\\W+$", "");
            System.err.println("PL/I: CONDITION condition raised in " + location() + " by SIGNAL CONDITION(" + name
                    + "), which has no ON-unit; execution continues");
            return;
        }
        if (cond.startsWith("CHECK")) return; // no ON-unit: the signal is simply ignored
        if (base.equals("NAME")) {
            nameMessage(f, "SIGNAL NAME");
            return;
        }
        if (base.equals("ENDPAGE") && f != null) {
            if (f.open && f.is(PFile.PRINT)) f.page();
            return;
        }
        String what = f != null ? base + "(" + f.name + ")" : base;
        pendingInfo.set(ci);
        throw signal(base, "SIGNAL " + what + (base.equals("ENDFILE") ? " with no ON-unit" : ""));
    }

    // ------------------------------------------------------- LABEL values

    public static Object labelVal(int id, String name) { return new LabelValue(id, name); }

    public static int labelId(Object l) {
        if (l == null) throw signal("ERROR", "GO TO a LABEL variable that has no value");
        return ((LabelValue) l).id;
    }

    public static int labelCmp(Object a, Object b) {
        if (a == b) return 0;
        if (a == null || b == null) return 1;
        return ((LabelValue) a).id == ((LabelValue) b).id ? 0 : 1;
    }

    /** L(k) for a subscripted label L with no label L(k) */
    public static RuntimeException labelRange(long k, String name) {
        return signal("SUBSCRIPTRANGE", "there is no label " + name + "(" + k + ")");
    }

    /** an OPTIONAL parameter used: its storage, or ERROR if its argument was omitted */
    public static Object given(Object storage, String name) {
        if (storage == null) throw signal("ERROR", "parameter " + name + " was omitted (it is OPTIONAL), so it cannot be used;"
                + " test it with OMITTED or PRESENT first");
        return storage;
    }

    /** OMITTED(x): 1 if OPTIONAL parameter x was omitted */
    public static int omitted(Object storage) {
        return storage == null ? 1 : 0;
    }

    public static RuntimeException errNoReturn() {
        // an E15 sort exit may end without RETURN once it has set return code 8 (it gives no record)
        if (Sort.inE15 > 0 && RTX.retcode == 8) return new Sort.NoRecord();
        return signal("ERROR", "function reached END without a RETURN statement");
    }

    public static RuntimeException selectFail() {
        return signal("ERROR", "no WHEN clause of SELECT was satisfied and there is no OTHERWISE");
    }

    // ------------------------------------------------------- EXTERNAL variables

    private static final Map<String, Object[]> externals = new HashMap<>();

    /**
     * The storage of an EXTERNAL variable: the one already made by another compilation unit, or
     * mine. sig describes its attributes; all declarations must agree.
     */
    public static synchronized Object external(Object mine, String name, String sig) {
        Object[] e = externals.get(name);
        if (e == null) {
            externals.put(name, new Object[] {sig, mine});
            return mine;
        }
        if (!e[0].equals(sig))
            throw signal("ERROR", "EXTERNAL " + name + " is declared as " + e[0] + " in one compilation unit and as "
                    + sig + " in another");
        return e[1];
    }

    // ----------------------------------------------------------------- cells

    public static long[] cellL(long v) { return new long[] {v}; }

    public static double[] cellD(double v) { return new double[] {v}; }

    public static String[] cellS(String v) { return new String[] {v}; }

    public static Object[] cellO(Object v) { return new Object[] {v}; }

    public static BigDecimal[] cellB(BigDecimal v) { return new BigDecimal[] {v}; }

    // ------------------------------------------------------------ formatting

    public static String fmtL(long v) { return Long.toString(v); }

    public static String fmtD(double v, int prec) {
        if (prec < 1) prec = 1;
        if (prec > 17) prec = 17;
        if (Double.isNaN(v) || Double.isInfinite(v)) return Double.toString(v);
        return String.format(Locale.ROOT, "%." + (prec - 1) + "E", v);
    }

    public static String fmtB(BigDecimal v, int scale) {
        if (scale >= 0) return v.setScale(scale, RoundingMode.DOWN).toPlainString();
        BigDecimal s = v.stripTrailingZeros();
        if (s.scale() < 0) s = s.setScale(0);
        return s.toPlainString();
    }


    // ========================================================= ENTRY variables

    public static Object entry(Class<?> cls, String method, Object[] captured, String name) {
        return new Entry(cls, method, captured, name);
    }

    /** a call through an ENTRY variable: args are the argument storages; returns the value, boxed */
    public static Object callEntry(Object e, Object[] args, String var) {
        if (e == null) throw signal("ERROR", "ENTRY variable " + var + " has no value");
        Entry en = (Entry) e;
        java.lang.reflect.Method m = en.method();
        Object[] all = args;
        if (en.captured.length > 0) {
            all = java.util.Arrays.copyOf(args, args.length + en.captured.length);
            System.arraycopy(en.captured, 0, all, args.length, en.captured.length);
        }
        if (m.getParameterCount() != all.length)
            throw signal("ERROR", "procedure " + en.name + " called through " + var + " with " + args.length
                    + (args.length == 1 ? " argument" : " arguments") + "; it has " + (m.getParameterCount() - en.captured.length)
                    + (m.getParameterCount() - en.captured.length == 1 ? " parameter" : " parameters"));
        Object[] where = Conds.saved(); // the procedure records its own lines (when lines are tracked)
        try {
            Object r = m.invoke(null, all);
            Conds.restore(where);
            return r;
        } catch (InvocationTargetException x) {
            Throwable c = x.getCause();
            if (c instanceof RuntimeException) throw (RuntimeException) c;
            if (c instanceof Error) throw (Error) c;
            throw new RuntimeException(c);
        } catch (IllegalArgumentException x) {
            throw signal("ERROR", "the arguments passed through " + var + " do not match the parameters of " + en.name);
        } catch (IllegalAccessException x) {
            throw new RuntimeException(x);
        }
    }

    // ================================================================== files

    public static final PFile SYSIN = new PFile("SYSIN", true);
    public static final PFile SYSPRINT = new PFile("SYSPRINT", true);

    static {
        SYSIN.declared = PFile.STREAM | PFile.INPUT;
        SYSPRINT.declared = PFile.STREAM | PFile.OUTPUT | PFile.PRINT;
    }

    /** EXTERNAL file constants by name */
    private static final Map<String, PFile> fileConsts = new HashMap<>();

    static {
        fileConsts.put("SYSIN", SYSIN);
        fileConsts.put("SYSPRINT", SYSPRINT);
    }

    static final java.util.List<PFile> openFiles = new java.util.ArrayList<>();
    private static final Map<Integer, PFile> filesById = new java.util.concurrent.ConcurrentHashMap<>();

    static {
        filesById.put(SYSIN.id, SYSIN);
        filesById.put(SYSPRINT.id, SYSPRINT);
    }

    private static InputStream stdinBytes;

    /** standard input as bytes, for SYSIN declared RECORD */
    static InputStream stdinBytes() {
        if (stdinBytes == null) stdinBytes = new BufferedInputStream(System.in);
        return stdinBytes;
    }

    static Reader stdin() {
        if (stdin == null) stdin = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
        return stdin;
    }

    static void opened(PFile f) {
        synchronized (openFiles) {
            if (!openFiles.contains(f)) openFiles.add(f);
        }
    }

    static void closed(PFile f) {
        synchronized (openFiles) {
            openFiles.remove(f);
        }
    }

    static PFile fileOfKey(String cond) {
        int k = cond.indexOf(':');
        if (k < 0 || cond.startsWith("CONDITION")) return null;
        try {
            return filesById.get(Integer.parseInt(cond.substring(k + 1)));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** A file constant: DECLARE name FILE attrs ENVIRONMENT(env). EXTERNAL files are shared by name. */
    public static synchronized Object declFile(String name, String attrs, String env, int external) {
        PFile f = external != 0 ? fileConsts.get(name) : null;
        if (f == null) {
            f = new PFile(name, false);
            if (external != 0) fileConsts.put(name, f);
            filesById.put(f.id, f);
        }
        int da = PFile.parseAttrs(attrs);
        // DCL SYSIN RECORD INPUT: standard input read record by record (likewise SYSPRINT RECORD OUTPUT)
        if (f.console && (da & PFile.RECORD) != 0) f.declared &= ~(PFile.STREAM | PFile.PRINT);
        f.declared |= da;
        if (env != null && !env.isEmpty()) f.env = env;
        return f;
    }

    /** FILENEW: a new file constant, with the declared attributes and ENVIRONMENT of like (if not null) */
    static synchronized Object newFile(PFile like) {
        PFile f = new PFile(like != null ? like.name : "FILENEW", false);
        filesById.put(f.id, f);
        if (like != null) {
            f.declared = like.declared;
            f.env = like.env;
        }
        return f;
    }

    public static Object sysprint() { return SYSPRINT; }

    public static Object sysin() { return SYSIN; }

    static PFile file(Object f) {
        if (f == null) throw signal("ERROR", "the FILE variable has no value");
        return (PFile) f;
    }

    /** condition name for ON / REVERT / SIGNAL ENDFILE(f) etc. */
    public static String fileCond(String cond, Object f) {
        return file(f).condKey(cond);
    }

    static volatile String onfile = "", onkey = "";

    /** Raise an I/O condition; returns if its ON-unit returns. With no ON-unit, ERROR is raised. */
    static void fileCondition(String cond, PFile f, String key, String msg) {
        onfile = f.name;
        onkey = key == null ? "" : key;
        if (!invokeUnit(f.condKey(cond))) throw signal(cond, msg);
    }

    /** Raise ENDPAGE: run its ON-unit (the caller knows there is one). */
    static void raiseFile(String cond, PFile f, String key) {
        onfile = f.name;
        onkey = key == null ? "" : key;
        invokeUnit(f.condKey(cond));
    }

    public static String onfile() { return onfile; }

    public static String onkey() { return onkey; }

    static volatile String datafield = "";

    public static String datafield() { return datafield; }

    // ------------------------------------------------------------ GET DATA / PUT DATA

    /** the items of one GET DATA: which data-list entry each one is for, and its subscripts and value */
    static final class DataIn {
        final List<Integer> target = new ArrayList<>();
        final List<int[]> subs = new ArrayList<>();
        final List<String> values = new ArrayList<>();
        int pos = -1;
        PFile file;
    }

    /**
     * GET DATA: read name=value items up to the ';'. spec: one line per data-list entry,
     * "QUALIFIED.NAME\tdimensions". An item naming no entry raises NAME (and is skipped).
     */
    public static Object getDataBegin(Object fo, String spec) {
        PFile f = (PFile) fo;
        DataIn in = new DataIn();
        in.file = f;
        String[] lines = spec.split("\n");
        String[] names = new String[lines.length];
        int[] dims = new int[lines.length];
        for (int i = 0; i < lines.length; i++) {
            int t = lines[i].indexOf('\t');
            names[i] = lines[i].substring(0, t);
            dims[i] = Integer.parseInt(lines[i].substring(t + 1));
        }
        List<String[]> items;
        synchronized (f) {
            items = f.readDataItems();
            f.count = 0;
        }
        if (items == null) {
            endOfInput(f);
            return in;
        }
        for (String[] it : items) {
            String field = it[2];
            if (it[1] == null) {
                datafield = field;
                onfile = f.name;
                onkey = "";
                if (!invokeUnit(f.condKey("NAME"))) nameMessage(f, "expected name=value, not '" + field + "'");
                continue;
            }
            String nm = it[0].replaceAll("\\s+", "").toUpperCase(Locale.ROOT);
            int[] subs = null;
            int p = nm.indexOf('(');
            String problem = null;
            if (p >= 0) {
                if (!nm.endsWith(")")) problem = "bad subscripts";
                else {
                    String[] parts = nm.substring(p + 1, nm.length() - 1).split(",");
                    subs = new int[parts.length];
                    for (int k = 0; k < parts.length; k++) {
                        try {
                            subs[k] = Integer.parseInt(parts[k].startsWith("+") ? parts[k].substring(1) : parts[k]);
                        } catch (NumberFormatException e) {
                            problem = "the subscript " + parts[k] + " is not a whole number";
                        }
                    }
                }
                nm = nm.substring(0, p);
            }
            int match = -1;
            if (problem == null) {
                for (int i = 0; i < names.length; i++) {
                    if (names[i].equals(nm) || names[i].endsWith("." + nm)) {
                        if (match >= 0 && !names[match].equals(nm)) {
                            if (names[i].equals(nm)) match = i;
                            else problem = nm + " is ambiguous: it could be " + names[match] + " or " + names[i];
                        } else if (match < 0) {
                            match = i;
                        }
                    }
                }
                if (problem == null && match < 0) problem = nm + " is not in the data list";
                if (problem == null) {
                    int want = dims[match], got = subs == null ? 0 : subs.length;
                    if (want != got)
                        problem = want == 0 ? names[match] + " is not an array"
                                : names[match] + " is an array: name an element, such as " + names[match] + "(" + "1,".repeat(want - 1) + "1)";
                }
            }
            if (problem != null) {
                datafield = field;
                onfile = f.name;
                onkey = "";
                if (!invokeUnit(f.condKey("NAME"))) nameMessage(f, problem + " (in '" + field + "')");
                continue;
            }
            in.target.add(match);
            in.subs.add(subs);
            in.values.add(it[1]);
        }
        return in;
    }

    private static void nameMessage(PFile f, String msg) {
        OUT.lock();
        try {
            if (SYSPRINT.col > 0) SYSPRINT.skipAbsorb = true; // the next SKIP is already done
            finish();
            System.err.println("PL/I: NAME condition raised on file " + (f == null ? "SYSIN" : f.name) + ": " + msg + "; the item is ignored");
        } finally {
            OUT.unlock();
        }
    }

    /** advance to the next item; 0 when there are no more */
    public static int getDataNext(Object h) {
        DataIn in = (DataIn) h;
        if (++in.pos >= in.target.size()) return 0;
        in.file.count++;
        return 1;
    }

    public static int getDataIs(Object h, int target) {
        DataIn in = (DataIn) h;
        return in.target.get(in.pos) == target ? 1 : 0;
    }

    public static String getDataValue(Object h) {
        DataIn in = (DataIn) h;
        return in.values.get(in.pos);
    }

    /** store the current item into the element of a its subscripts name */
    public static void getDataArr(Object h, PArr a, int kind, int len, int varying, int scale) {
        DataIn in = (DataIn) h;
        int[] s = in.subs.get(in.pos);
        int idx = 0;
        for (int d = 0; d < s.length; d++) {
            int k = s[d] - a.lo[d];
            if (k < 0 || k >= a.ext[d])
                throw signal("SUBSCRIPTRANGE", "GET DATA: subscript " + s[d] + " out of range " + a.lo[d] + ":"
                        + (a.lo[d] + a.ext[d] - 1) + " in dimension " + (d + 1));
            idx = idx * a.ext[d] + k;
        }
        storeElem(a, idx, in.values.get(in.pos), kind, len, varying, scale);
    }

    /** PUT DATA of a whole array: NAME(1)=... NAME(2)=... */
    public static void putDataArr(Object f, String name, PArr a, int kind, int p) {
        PFile pf = (PFile) f;
        int n = a.lo.length;
        int[] sub = new int[n];
        for (int i = 0; i < a.size; i++) {
            int r = i;
            for (int d = n - 1; d >= 0; d--) {
                sub[d] = a.lo[d] + (a.ext[d] == 0 ? 0 : r % a.ext[d]);
                if (a.ext[d] != 0) r /= a.ext[d];
            }
            StringBuilder sb = new StringBuilder(name).append('(');
            for (int d = 0; d < n; d++) sb.append(d > 0 ? "," : "").append(sub[d]);
            sb.append(")=");
            String v = elemStr(a, i, kind, p, true);
            sb.append(kind == 2 ? quote(v) : v);
            pf.listItem(sb.toString());
        }
    }

    public static long lineno(Object f) { return file(f).line; }

    public static long pageno(Object f) { return file(f).page; }

    public static long count(Object f) { return file(f).count; }

    /** OPEN FILE(f) options; title null, linesize and pagesize &lt; 0 when not given */
    public static void open(Object f, String opts, String title, long ls, long ps) {
        PFile p = file(f);
        p.open(PFile.parseAttrs(opts), title, ls, ps);
    }

    public static void close(Object f) {
        file(f).close();
    }

    /** the file, opened implicitly if need be, for a statement that needs attributes 'need' */
    static PFile ready(Object fo, int need, String stmt) {
        PFile f = file(fo);
        if (!f.open) {
            int implied = need;
            if ((need & PFile.RECORD) != 0 && (f.declared & PFile.UPDATE) != 0) implied = PFile.RECORD | PFile.UPDATE;
            f.open(implied, null, -1, -1);
            if (!f.open) throw signal("ERROR", stmt + ": file " + f.name + " could not be opened");
        }
        return f;
    }

    // ------------------------------------------------------- stream output

    /** start of a PUT statement: the file to write to */
    public static Object putFile(Object fo) {
        PFile f = ready(fo, PFile.STREAM | PFile.OUTPUT, "PUT");
        f.need(PFile.STREAM, "PUT");
        f.need(PFile.OUTPUT, "PUT");
        f.count = 0;
        return f;
    }

    /** PUT STRING(s): output goes to a string, assigned to s at the end */
    public static Object putString() {
        PFile f = new PFile("STRING", false);
        f.isString = true;
        f.sbuf = new StringBuilder();
        f.attrs = PFile.STREAM | PFile.OUTPUT;
        f.open = true;
        f.anyOutput = true;
        f.linesize = Integer.MAX_VALUE;
        return f;
    }

    public static String putStringEnd(Object f) {
        return ((PFile) f).sbuf.toString();
    }

    public static void skip(Object f, long n) {
        PFile p = (PFile) f;
        if (p.isString) throw signal("ERROR", "SKIP cannot be used with PUT STRING");
        p.skip(n);
    }

    public static void page(Object f) { ((PFile) f).page(); }

    public static void line(Object f, long n) { ((PFile) f).lineTo(n); }

    public static void putL(Object f, long v) { ((PFile) f).listItem(fmtL(v)); }

    public static void putD(Object f, double v, int prec) { ((PFile) f).listItem(fmtD(v, prec)); }

    public static void putB(Object f, BigDecimal v, int scale) { ((PFile) f).listItem(fmtB(v, scale)); }

    public static void putS(Object f, String s) { ((PFile) f).listString(s); }

    public static void putBit(Object f, String s) { ((PFile) f).listItem("'" + s + "'B"); }

    /** an item of PUT DATA, already formatted as NAME=value */
    public static void putData(Object f, String s) { ((PFile) f).listItem(s); }

    /** Element kinds: 0 FIXED BIN, 1 FLOAT, 2 CHAR, 3 FIXED DEC, 4 BIT. */
    public static void putArr(Object f, PArr a, int kind, int p) {
        PFile pf = (PFile) f;
        for (int i = 0; i < a.size; i++) {
            if (kind == 2) pf.listString(a.s[i]);
            else pf.listItem(elemStr(a, i, kind, p, true));
        }
    }

    static String elemStr(PArr a, int i, int kind, int p, boolean list) {
        switch (kind) {
            case 0: return p == 64 ? Long.toUnsignedString(a.l[i]) : fmtL(a.l[i]); // 64: UNSIGNED FIXED BIN(64)
            case 1: return fmtD(a.d[i], p);
            case 3: return fmtB(a.b[i], p);
            case 4: return list ? "'" + a.s[i] + "'B" : a.s[i];
            case 5: return a.o != null ? Cplx.of(a.o[i]).format(p) : a.s[i];
            default: return a.s[i];
        }
    }

    /** end of a PUT statement: a tcp:// file sends its output now */
    public static void putDone(Object f) {
        PFile p = (PFile) f;
        if (p.net != null) p.flush();
    }

    public static void putDataEnd(Object f) { ((PFile) f).emit(";"); }

    public static String quote(String s) { return "'" + s.replace("'", "''") + "'"; }

    // ------------------------------------------------------------ edit output

    public static void editBegin(Object f, String fmt) { ((PFile) f).editBegin(fmt); }

    /** a format code string with the value of expression k put in place of #k */
    public static String fmtSub(String codes, int k, long v) {
        return codes.replaceAll("#" + k + "(?![0-9])", String.valueOf(Math.max(v, 0)));
    }

    static boolean isDataFormat(String c) {
        char k = c.charAt(0);
        return k == 'A' || k == 'F' || k == 'E' || k == 'B' || k == 'Q' || k == 'N' || k == 'Y';
    }

    public static void editEnd(Object f) { ((PFile) f).editEnd(); }

    /** bits ('0101...') as digits of n bits each: n = 3 octal, 4 hexadecimal */
    static String radixDigits(String bits, int n) {
        for (int i = 0; i < bits.length(); i++)
            if (bits.charAt(i) != '0' && bits.charAt(i) != '1') throw conv(bits, "BIT for a B" + n + " format item");
        int pad = (n - bits.length() % n) % n;
        String b = "0".repeat(pad) + bits;
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < b.length(); i += n) sb.append(Character.toUpperCase(Character.forDigit(Integer.parseInt(b.substring(i, i + n), 2), 1 << n)));
        return sb.toString();
    }

    static int[] widths(String c) {
        String r = c.substring(1);
        if (r.isEmpty()) return new int[0];
        String[] p = r.split("\\.");
        int[] w = new int[p.length];
        for (int i = 0; i < p.length; i++) w[i] = Integer.parseInt(p[i]);
        return w;
    }

    static String justifyRight(String s, int w) {
        if (s.length() > w) return "*".repeat(w);
        return " ".repeat(w - s.length()) + s;
    }

    static String fitLeft(String s, int w) {
        if (s.length() >= w) return s.substring(0, w);
        return s + " ".repeat(w - s.length());
    }

    static void editNumber(PFile f, BigDecimal v, double dv, boolean isFloat) {
        String c = f.nextData();
        if (c.charAt(0) == 'Q') {
            // P'picture'
            Pic p = fmtPic(c);
            if (!p.numeric()) {
                String s = isFloat ? fmtD(dv, 6) : fmtB(v, -1);
                f.emit(p.check(fitChar(s.trim(), p.len)));
                return;
            }
            f.emit(isFloat ? p.edit(dv) : p.edit(v));
            return;
        }
        int[] w = widths(c);
        switch (c.charAt(0)) {
            case 'F': {
                if (w.length == 0) throw new PLIError("ERROR", "F format needs a width");
                int d = w.length > 1 ? w[1] : 0;
                BigDecimal x = isFloat ? toBig(dv) : v;
                if (w.length > 2) x = x.movePointRight(w[2]); // F(w,d,p): the value times 10**p
                String s = x.setScale(d, RoundingMode.HALF_UP).toPlainString();
                if (s.startsWith("-") && x.setScale(d, RoundingMode.HALF_UP).signum() == 0) s = s.substring(1);
                f.emit(justifyRight(s, w[0]));
                break;
            }
            case 'E': {
                if (w.length == 0) throw new PLIError("ERROR", "E format needs a width");
                int d = w.length > 1 ? w[1] : Math.max(w[0] - 7, 0);
                double x = isFloat ? dv : v.doubleValue();
                if (w.length > 2 && w[2] != d + 1) {
                    f.emit(justifyRight(eSignificant(x, d, w[2]), w[0]));
                    break;
                }
                f.emit(justifyRight(String.format(Locale.ROOT, "%." + d + "E", x), w[0]));
                break;
            }
            case 'A': {
                String s = isFloat ? fmtD(dv, 6) : fmtB(v, -1);
                f.emit(w.length == 0 ? s : fitLeft(s, w[0]));
                break;
            }
            default: {
                String s = isFloat ? Long.toBinaryString((long) dv) : v.toBigInteger().toString(2);
                f.emit(w.length == 0 ? s : fitLeft(s, w[0]));
            }
        }
    }

    /** E(w,d,s): s significant digits, d of them after the point (so s-d before it) */
    static String eSignificant(double x, int d, int s) {
        if (s < d || s < 1) throw signal("ERROR", "E(w," + d + "," + s + "): s must be at least d and at least 1");
        int lead = s - d;
        if (x == 0) return (lead == 0 ? "0" : "0".repeat(lead)) + (d > 0 ? "." + "0".repeat(d) : "") + "E+00";
        BigDecimal r = toBig(x).round(new java.math.MathContext(s, RoundingMode.HALF_UP));
        int adj = r.precision() - r.scale() - 1; // exponent of the first digit
        int exp = adj - (lead - 1);
        BigDecimal m = r.movePointLeft(exp).setScale(d, RoundingMode.HALF_UP);
        String ms = m.toPlainString();
        if (lead == 0 && ms.startsWith("0.")) ms = ms.substring(1);
        else if (lead == 0 && ms.startsWith("-0.")) ms = "-" + ms.substring(2);
        return ms + "E" + (exp < 0 ? "-" : "+") + (Math.abs(exp) < 10 ? "0" : "") + Math.abs(exp);
    }

    static BigDecimal toBig(double d) {
        if (Double.isNaN(d) || Double.isInfinite(d)) throw signal("CONVERSION", "cannot convert " + d);
        return BigDecimal.valueOf(d);
    }

    public static void editL(Object f, long v) { editNumber((PFile) f, BigDecimal.valueOf(v), 0, false); }

    public static void editD(Object f, double v) { editNumber((PFile) f, null, v, true); }

    public static void editB(Object f, BigDecimal v) { editNumber((PFile) f, v, 0, false); }

    public static void editS(Object fo, String s) {
        PFile f = (PFile) fo;
        String c = f.nextData();
        if (c.charAt(0) == 'Q' && !fmtPic(c).numeric()) {
            Pic p = fmtPic(c);
            f.emit(p.check(fitChar(s, p.len)));
            return;
        }
        int[] w = c.charAt(0) == 'Q' ? new int[0] : widths(c);
        char k = c.charAt(0);
        if (k == 'Y') {
            // B2 B3 B4: the bit string as digits of 2, 3 or 4 bits (zeros added on the left)
            String d = radixDigits(s, w[0]);
            f.emit(w.length < 2 ? d : fitLeft(d, w[1]));
        } else if (k == 'A' || k == 'B') {
            f.emit(w.length == 0 ? s : fitLeft(s, w[0]));
        } else {
            f.fpos--; // re-read the same format item as a number
            if (f.fpos < 0) f.fpos = f.fmt.length - 1;
            f.count--;
            editNumber(f, strToDec(s, -1), 0, false);
        }
    }

    public static void editBit(Object f, String s) { editS(f, s); }

    public static void editArr(Object f, PArr a, int kind, int p) {
        for (int i = 0; i < a.size; i++) {
            switch (kind) {
                case 0:
                    if (p == 64) editB(f, RTX.u64ToDec(a.l[i])); // UNSIGNED FIXED BIN(64)
                    else editL(f, a.l[i]);
                    break;
                case 1: editD(f, a.d[i]); break;
                case 3: editB(f, a.b[i]); break;
                default: editS(f, a.s[i]);
            }
        }
    }

    // ------------------------------------------------------------ stream input

    /** start of a GET statement: the file to read from */
    public static Object getFile(Object fo) {
        PFile f = ready(fo, PFile.STREAM | PFile.INPUT, "GET");
        f.need(PFile.STREAM, "GET");
        f.need(PFile.INPUT, "GET");
        f.count = 0;
        f.copy = null;
        if (f.term) out.flush();
        return f;
    }

    /** GET ... COPY: start recording what the GET reads */
    public static void getCopyBegin(Object fo) {
        ((PFile) fo).copy = new StringBuilder();
    }

    /** GET ... COPY(file): write what the GET read to file, line by line */
    public static void getCopyEnd(Object fo, Object to) {
        PFile f = (PFile) fo;
        String text = f.copy == null ? "" : f.copy.toString();
        f.copy = null;
        if (text.isEmpty()) return;
        PFile o = (PFile) putFile(to);
        OUT.lock();
        try {
            synchronized (o) {
                if (text.endsWith("\n")) text = text.substring(0, text.length() - 1);
                if (o.col > 0) o.skip(1);
                String[] lines = text.split("\n", -1);
                for (int i = 0; i < lines.length; i++) {
                    if (i > 0) o.skip(1);
                    o.emit(lines[i]);
                }
            }
        } finally {
            OUT.unlock();
        }
    }

    /** GET STRING(s): input comes from the value of s */
    public static Object getString(String s) {
        PFile f = new PFile("STRING", false);
        f.isString = true;
        f.r = new StringReader(s);
        f.attrs = PFile.STREAM | PFile.INPUT;
        f.open = true;
        return f;
    }

    private static String endOfInput(PFile f) {
        if (f.isString) throw signal("ERROR", "GET STRING: the string has no more data");
        fileCondition("ENDFILE", f, null, f == SYSIN ? "end of file reached on SYSIN" : "end of file reached on file " + f.name);
        return null;
    }

    /** GET LIST item: the next token, or null at end of file (after the ENDFILE ON-unit ran). */
    public static String getItem(Object fo) {
        PFile f = (PFile) fo;
        synchronized (f) {
            String t = f.readToken();
            if (t == null) return endOfInput(f);
            f.count++;
            return t;
        }
    }

    public static void getSkip(Object fo, long n) {
        PFile f = (PFile) fo;
        synchronized (f) {
            f.skipLines(Math.max(n, 1));
        }
    }

    static void storeElem(PArr a, int i, String t, int kind, int len, int varying, int scale) {
        switch (kind) {
            case 0: a.l[i] = strToLong(t); break;
            case 1: a.d[i] = strToDbl(t); break;
            case 3: a.b[i] = strToDec(t, scale); break;
            case 4: a.s[i] = varying != 0 ? fitVarBit(strToBit(t), len) : fitBit(strToBit(t), len); break;
            case 5: a.o[i] = Cplx.parse(t); break;
            default: a.s[i] = varying != 0 ? fitVar(t, len) : fitChar(t, len);
        }
    }

    /** GET LIST into a whole array. Returns 0 if end of file was hit. */
    public static int getArr(Object fo, PArr a, int kind, int len, int varying, int scale) {
        for (int i = 0; i < a.size; i++) {
            String t = getItem(fo);
            if (t == null) return 0;
            storeElem(a, i, t, kind, len, varying, scale);
        }
        return 1;
    }

    public static void getEditBegin(Object f, String fmt) { ((PFile) f).editBegin(fmt); }

    public static void getEditEnd(Object f) {
        PFile p = (PFile) f;
        synchronized (p) {
            p.inEditEnd();
        }
    }

    /**
     * GET EDIT item: the field for the next data format item, converted to the text of its
     * value (F(w,d) inserts the decimal point). Null at end of file.
     */
    public static String getEditItem(Object fo) {
        PFile f = (PFile) fo;
        synchronized (f) {
            String c = f.nextInData();
            if (c.equals("N")) {
                // L: the rest of the line, and on to the next one
                String s = f.restOfLine();
                if (s == null) return endOfInput(f);
                f.count++;
                return s;
            }
            if (c.charAt(0) == 'Q') {
                Pic p = fmtPic(c);
                String s = f.field(p.len);
                if (s == null) return endOfInput(f);
                f.count++;
                return p.numeric() ? p.deedit(s) : p.check(s);
            }
            int[] w = widths(c);
            char k = c.charAt(0);
            if (k == 'Y') throw signal("ERROR", "the B" + w[0] + " format item can only be used for output");
            if (w.length == 0 && k != 'A')
                throw signal("ERROR", "format item " + k + " needs a field width for input");
            String s = f.field(w.length == 0 ? -1 : w[0]);
            if (s == null) return endOfInput(f);
            f.count++;
            switch (k) {
                case 'F': {
                    String t = s.trim();
                    if (t.isEmpty()) return "0";
                    int shift = 0;
                    if (w.length > 1 && w[1] > 0 && t.indexOf('.') < 0 && t.indexOf('E') < 0 && t.indexOf('e') < 0) shift = w[1];
                    if (w.length > 2) shift += w[2]; // F(w,d,p): the value read is divided by 10**p
                    if (shift != 0) {
                        try {
                            return new BigDecimal(t).movePointLeft(shift).toPlainString();
                        } catch (NumberFormatException e) {
                            throw conv(s, "FIXED");
                        }
                    }
                    return t;
                }
                case 'E': {
                    String t = s.trim();
                    return t.isEmpty() ? "0" : t;
                }
                case 'B': return s.trim();
                default: return s;
            }
        }
    }

    public static int getEditArr(Object fo, PArr a, int kind, int len, int varying, int scale) {
        for (int i = 0; i < a.size; i++) {
            String t = getEditItem(fo);
            if (t == null) return 0;
            storeElem(a, i, t, kind, len, varying, scale);
        }
        return 1;
    }

    // ------------------------------------------------------------- record I/O

    /**
     * READ FILE(f) INTO(x) [KEY(k)]: parts are the storage of x (cells and arrays), layout its
     * record layout. Returns the record's key ("" if it has none), or null if no record was read.
     */
    public static String read(Object fo, Object[] parts, String layout, String key) {
        PFile f = ready(fo, PFile.RECORD | PFile.INPUT, "READ");
        f.need(PFile.RECORD, "READ");
        String[] k = {""};
        byte[] rec = f.read(key, k);
        if (rec == null) return null;
        boolean whole = layout.startsWith("L");
        int varLen = PFile.decode(rec, parts, layout, f.recordMap());
        if (whole) {
            int max = Integer.parseInt(layout.substring(1));
            if (rec.length > max) fileCondition("RECORD", f, null, "a record of " + rec.length + " bytes read from file "
                    + f.name + " is longer than the VARYING string (" + max + ")");
        } else if (rec.length > varLen || (rec.length < varLen && (f.fixed || f.org != PFile.CONSECUTIVE))) {
            fileCondition("RECORD", f, null, "a record of " + rec.length + " bytes was read from file " + f.name
                    + " into a variable of " + varLen + " bytes");
        }
        return k[0];
    }

    public static void write(Object fo, Object[] parts, String layout, String key) {
        PFile f = ready(fo, PFile.RECORD | PFile.OUTPUT, "WRITE");
        f.need(PFile.RECORD, "WRITE");
        f.write(PFile.encode(parts, layout, f.recordMap()), key);
    }

    /** LOCATE: the allocation becomes the next record of the file, written when the file is next written or closed */
    public static void locate(Object fo, Object[] parts, String layout, String key) {
        PFile f = ready(fo, PFile.RECORD | PFile.OUTPUT, "LOCATE");
        f.need(PFile.RECORD, "LOCATE");
        if (!f.is(PFile.OUTPUT)) throw signal("ERROR", "LOCATE needs file " + f.name + " open for OUTPUT");
        f.locate(parts, layout, key);
    }

    public static void rewrite(Object fo, Object[] parts, String layout, String key) {
        PFile f = ready(fo, PFile.RECORD | PFile.UPDATE, "REWRITE");
        f.need(PFile.RECORD, "REWRITE");
        if (parts == null) throw signal("ERROR", "REWRITE on file " + f.name + " needs FROM");
        f.rewrite(PFile.encode(parts, layout, f.recordMap()), key);
    }

    public static void delete(Object fo, String key) {
        PFile f = ready(fo, PFile.RECORD | PFile.UPDATE, "DELETE");
        f.need(PFile.RECORD, "DELETE");
        f.delete(key);
    }

    // ---------------------------------------------------------------- DISPLAY

    public static void display(String s) {
        OUT.lock();
        try {
            if (SYSPRINT.term && SYSPRINT.col > 0) {
                out.print('\n');
                SYSPRINT.col = 0;
                SYSPRINT.skipAbsorb = true; // the line is ended: the next SKIP has nothing left to do
            }
            out.print(s);
            out.print('\n');
            out.flush();
            SYSPRINT.anyOutput = true;
        } finally {
            OUT.unlock();
        }
    }

    /** DISPLAY (s) REPLY (r): the reply is the next line of the terminal input */
    public static String displayReply(String s) {
        display(s);
        synchronized (SYSIN) {
            StringBuilder sb = new StringBuilder();
            try {
                Reader in = stdin();
                int c;
                while ((c = in.read()) != -1 && c != '\n') if (c != '\r') sb.append((char) c);
                if (c == -1 && sb.length() == 0) return "";
            } catch (IOException e) {
                return "";
            }
            return sb.toString();
        }
    }

    // ------------------------------------------------------------ conversions

    static RuntimeException conv(String s, String to) {
        return signal("CONVERSION", "cannot convert '" + s + "' to " + to);
    }

    public static long strToLong(String s) {
        while (true) {
            String t = s.trim();
            if (t.isEmpty()) return 0;
            try {
                return Long.parseLong(t);
            } catch (NumberFormatException e) {
                try {
                    return new BigDecimal(t).longValue();
                } catch (NumberFormatException e2) {
                    s = convRetry(s, badNumberChar(s), "FIXED");
                }
            }
        }
    }

    public static double strToDbl(String s) {
        while (true) {
            String t = s.trim();
            if (t.isEmpty()) return 0;
            try {
                return Double.parseDouble(t);
            } catch (NumberFormatException e) {
                s = convRetry(s, badNumberChar(s), "FLOAT");
            }
        }
    }

    public static BigDecimal strToDec(String s, int scale) {
        while (true) {
            String t = s.trim();
            if (t.isEmpty()) return decScale(BigDecimal.ZERO, Math.max(scale, 0));
            try {
                return decScale(new BigDecimal(t), scale);
            } catch (NumberFormatException e) {
                s = convRetry(s, badNumberChar(s), "FIXED DECIMAL");
            }
        }
    }

    public static BigDecimal decScale(BigDecimal v, int scale) {
        return scale < 0 ? v : v.setScale(scale, RoundingMode.DOWN);
    }

    public static BigDecimal dblToDec(double d, int scale) {
        return decScale(toBig(d), scale);
    }

    public static String strToBit(String s) {
        outer:
        while (true) {
            for (int i = 0; i < s.length(); i++) {
                char c = s.charAt(i);
                if (c != '0' && c != '1') {
                    s = convRetry(s, i, "BIT");
                    continue outer;
                }
            }
            return s;
        }
    }

    public static long bitToLong(String s) {
        if (s.isEmpty()) return 0;
        return new BigInteger(s, 2).longValue();
    }

    public static String longToBit(long v, int p) {
        String b = Long.toBinaryString(Math.abs(v));
        if (b.length() >= p) return b.substring(b.length() - p);
        return "0".repeat(p - b.length()) + b;
    }

    /** FIXED BIN(p,q): v (of decimal scale max(q,0)) truncated to a multiple of 2**-q */
    public static BigDecimal binScale(BigDecimal v, int q) {
        BigDecimal f = BigDecimal.valueOf(2).pow(Math.abs(q));
        if (q > 0) return v.multiply(f).setScale(0, RoundingMode.DOWN).divide(f).setScale(q);
        return v.divide(f, 0, RoundingMode.DOWN).multiply(f).setScale(0);
    }

    /** SIZE of FIXED BIN(p,q): v * 2**q must fit in p bits */
    public static BigDecimal sizeBin(BigDecimal v, int p, int q) {
        java.math.BigInteger u = (q >= 0 ? v.multiply(BigDecimal.valueOf(2).pow(q)) : v.divide(BigDecimal.valueOf(2).pow(-q)))
                .toBigInteger().abs();
        if (u.bitLength() > p) {
            RuntimeException e = sizeCond("value " + v.toPlainString() + " does not fit in FIXED BIN(" + p + "," + q + ")");
            if (e != null) throw e;
        }
        return v;
    }

    public static String fitBit(String s, int n) {
        if (s.length() == n) return s;
        if (s.length() > n) return s.substring(0, n);
        return s + "0".repeat(n - s.length());
    }

    /** BIT(n) VARYING: at most n bits */
    public static String fitVarBit(String s, int n) {
        return s.length() > n ? s.substring(0, n) : s;
    }

    public static String fitVarBitZ(String s, int n) {
        if (s.length() > n) return strSize(s, n, true);
        return s;
    }

    public static int bitTrue(String s) { return s.indexOf('1') >= 0 ? 1 : 0; }

    public static String boolToBit(int b) { return b != 0 ? "1" : "0"; }

    // SIZE and STRINGSIZE, where a prefix enables them

    static RuntimeException sizeCond(String msg) {
        CondInfo ci = new CondInfo("SIZE", oncodeOf("SIZE", msg, false));
        if (invokeUnit("SIZE", ci)) return null; // the ON-unit returned: go on with the value
        invokeUnit("ERROR", ci);
        return new PLIError("SIZE", msg);
    }

    /** FIXED BIN(p) (or FIXED DEC(p) when dec): v must fit in p bits (digits) */
    public static long sizeL(long v, int p, int dec) {
        long max;
        if (dec != 0) max = p >= 19 ? Long.MAX_VALUE : (long) Math.pow(10, p) - 1;
        else max = p >= 63 ? Long.MAX_VALUE : (1L << p) - 1;
        if (v > max || v < -max) {
            RuntimeException e = sizeCond("value " + v + " does not fit in FIXED " + (dec != 0 ? "DEC(" : "BIN(") + p + ")");
            if (e != null) throw e;
        }
        return v;
    }

    /** FIXED DEC(p,q): v (already of scale q) must have at most p digits */
    public static BigDecimal sizeB(BigDecimal v, int p) {
        if (v.unscaledValue().abs().toString().length() > p) {
            RuntimeException e = sizeCond("value " + v.toPlainString() + " does not fit in FIXED DEC(" + p + "," + v.scale() + ")");
            if (e != null) throw e;
        }
        return v;
    }

    static String strSize(String s, int n, boolean bit) {
        CondInfo ci = new CondInfo("STRINGSIZE", oncodeOf("STRINGSIZE", null, false));
        if (!invokeUnit("STRINGSIZE", ci)) {
            // no ON-unit: the implicit action is a message, and the string is truncated
            System.err.println("PL/I: STRINGSIZE condition raised in " + location() + ": a " + (bit ? "bit " : "") + "string of length "
                    + s.length() + " is truncated to " + n);
        }
        return s.substring(0, n);
    }

    public static String fitCharZ(String s, int n) {
        if (s.length() > n) return strSize(s, n, false);
        return fitChar(s, n);
    }

    public static String fitVarZ(String s, int n) {
        if (s.length() > n) return strSize(s, n, false);
        return fitVar(s, n);
    }

    public static String fitBitZ(String s, int n) {
        if (s.length() > n) return strSize(s, n, true);
        return fitBit(s, n);
    }

    public static String fitChar(String s, int n) {
        int len = s.length();
        if (len == n) return s;
        if (len > n) return s.substring(0, n);
        return s + " ".repeat(n - len);
    }

    public static String fitVar(String s, int n) {
        return s.length() > n ? s.substring(0, n) : s;
    }

    /** Assignment to a CHAR(*) parameter: keep the parameter's current length. */
    public static String fitLike(String s, String old) {
        return fitChar(s, old.length());
    }

    public static String blanks(int n) { return " ".repeat(n); }

    public static String zeros(int n) { return "0".repeat(n); }

    // ------------------------------------------------------------ bit strings

    static String padBits(String s, int n) {
        return s.length() >= n ? s : s + "0".repeat(n - s.length());
    }

    public static String bitAnd(String a, String b) {
        int n = Math.max(a.length(), b.length());
        a = padBits(a, n);
        b = padBits(b, n);
        char[] r = new char[n];
        for (int i = 0; i < n; i++) r[i] = (a.charAt(i) == '1' && b.charAt(i) == '1') ? '1' : '0';
        return new String(r);
    }

    public static String bitXor(String a, String b) {
        int n = Math.max(a.length(), b.length());
        a = padBits(a, n);
        b = padBits(b, n);
        char[] r = new char[n];
        for (int i = 0; i < n; i++) r[i] = a.charAt(i) != b.charAt(i) ? '1' : '0';
        return new String(r);
    }

    public static String bitOr(String a, String b) {
        int n = Math.max(a.length(), b.length());
        a = padBits(a, n);
        b = padBits(b, n);
        char[] r = new char[n];
        for (int i = 0; i < n; i++) r[i] = (a.charAt(i) == '1' || b.charAt(i) == '1') ? '1' : '0';
        return new String(r);
    }

    public static String bitNot(String a) {
        char[] r = new char[a.length()];
        for (int i = 0; i < r.length; i++) r[i] = a.charAt(i) == '1' ? '0' : '1';
        return new String(r);
    }

    public static int cmpBit(String a, String b) {
        int n = Math.max(a.length(), b.length());
        return Integer.signum(padBits(a, n).compareTo(padBits(b, n)));
    }

    public static int cmpStr(String a, String b) {
        int la = a.length(), lb = b.length();
        int n = Math.max(la, lb);
        CharMap m = CharMap.rep;
        if (!m.ascii()) {
            // DEFAULT(EBCDIC): characters are ordered by their EBCDIC bytes
            for (int i = 0; i < n; i++) {
                char x = i < la ? a.charAt(i) : ' ';
                char y = i < lb ? b.charAt(i) : ' ';
                if (x == y) continue;
                int bx = x > 255 ? x : m.toByte(x), by = y > 255 ? y : m.toByte(y);
                if (bx != by) return bx < by ? -1 : 1;
                return x < y ? -1 : 1;
            }
            return 0;
        }
        for (int i = 0; i < n; i++) {
            char x = i < la ? a.charAt(i) : ' ';
            char y = i < lb ? b.charAt(i) : ' ';
            if (x != y) return x < y ? -1 : 1;
        }
        return 0;
    }

    // ------------------------------------------------------- string builtins

    static RuntimeException strRange(String what) {
        return signal("STRINGRANGE", what);
    }

    /**
     * SUBSTR out of range: true if it goes on with the revised SUBSTR (IBM's rule, the part of the string
     * that exists): when STRINGRANGE is disabled, or its ON-unit returns. Otherwise STRINGRANGE's
     * implicit action here: ERROR, and the program ends.
     */
    static boolean strRangeGoOn(String what) {
        if (Conds.disabled("STRINGRANGE")) return true;
        CondInfo ci = new CondInfo("STRINGRANGE", oncodeOf("STRINGRANGE", what, false));
        if (invokeUnit("STRINGRANGE", ci)) return true;
        invokeUnit("ERROR", ci);
        throw new PLIError("STRINGRANGE", what);
    }

    public static String substr(String s, long i, long n) {
        if (i < 1 || n < 0 || i - 1 + n > s.length()) {
            strRangeGoOn("SUBSTR(string of length " + s.length() + ", " + i + ", " + n + ")");
            // STRINGRANGE disabled, or its ON-unit returned: the part of the string that exists
            long a = Math.max(i, 1), e = Math.min(i - 1 + Math.max(n, 0), s.length());
            return a > e ? "" : s.substring((int) a - 1, (int) e);
        }
        return s.substring((int) i - 1, (int) (i - 1 + n));
    }

    public static String substr2(String s, long i) {
        return substr(s, i, s.length() - i + 1);
    }

    public static String substrAssign(String t, long i, long n, String v) {
        if (i < 1 || n < 0 || i - 1 + n > t.length()) {
            strRangeGoOn("SUBSTR pseudovariable (" + i + ", " + n + ") on string of length " + t.length());
            long a = Math.max(i, 1), e = Math.min(i - 1 + Math.max(n, 0), t.length());
            if (a > e) return t;
            return t.substring(0, (int) a - 1) + fitChar(v, (int) (e - a + 1)) + t.substring((int) e);
        }
        return t.substring(0, (int) i - 1) + fitChar(v, (int) n) + t.substring((int) (i - 1 + n));
    }

    public static String zeroBits(int n) { return "0".repeat(Math.max(n, 0)); }

    /** ALLOCATE of a self-defining structure: member to of rec gets the length of member from */
    public static void referLength(Object rec, int from, int isArray, Object rec2, int to) {
        Rec r = (Rec) rec;
        Object m = r.m[from];
        long n;
        if (isArray != 0) {
            PArr a = (PArr) m;
            n = a.size > 0 ? a.s[0].length() : 0;
        } else {
            n = ((String[]) m)[0].length();
        }
        ((long[]) r.m[to])[0] = n;
    }

    /** ALLOCATE of a self-defining structure: member to of rec gets upper bound d of array member from */
    public static void referBound(Object rec, int from, int d, Object rec2, int to) {
        Rec r = (Rec) rec;
        PArr a = (PArr) r.m[from];
        ((long[]) r.m[to])[0] = a.lo[d] + a.ext[d] - 1;
    }

    // ------------------------------------------------------------ COMPLEX

    public static Object cplxZero() { return Cplx.ZERO; }

    public static Object cplxOf(double re) { return new Cplx(re, 0); }

    public static Object cplx2(double re, double im) { return new Cplx(re, im); }

    public static double cRe(Object z) { return Cplx.of(z).re; }

    public static double cIm(Object z) { return Cplx.of(z).im; }

    public static Object cAdd(Object a, Object b) { return Cplx.of(a).add(Cplx.of(b)); }

    public static Object cSub(Object a, Object b) { return Cplx.of(a).sub(Cplx.of(b)); }

    public static Object cMul(Object a, Object b) { return Cplx.of(a).mul(Cplx.of(b)); }

    public static Object cDiv(Object a, Object b) { return Cplx.of(a).div(Cplx.of(b)); }

    public static Object cPow(Object a, Object b) { return Cplx.of(a).pow(Cplx.of(b)); }

    public static Object cNeg(Object a) {
        Cplx z = Cplx.of(a);
        return new Cplx(-z.re, -z.im);
    }

    /** 0 when equal (only = and ^= are allowed for complex values) */
    public static int cCmp(Object a, Object b) { return Cplx.of(a).equals(Cplx.of(b)) ? 0 : 1; }

    public static double cAbs(Object a) { return Cplx.of(a).abs(); }

    public static Object cConjg(Object a) {
        Cplx z = Cplx.of(a);
        return new Cplx(z.re, -z.im);
    }

    public static Object cFix(Object a, int scale) { return Cplx.of(a).fix(scale); }

    /** a complex math function: SQRT EXP LOG SIN COS TAN SINH COSH TANH */
    public static Object cFunc(Object a, String f) {
        Cplx z = Cplx.of(a);
        switch (f) {
            case "SQRT": return z.sqrt();
            case "EXP": return z.exp();
            case "LOG": return z.log();
            case "SIN": return z.sin();
            case "COS": return z.cos();
            case "TAN": return z.sin().div(z.cos());
            case "SINH": return z.sinh();
            case "COSH": return z.cosh();
            case "TANH": return z.sinh().div(z.cosh());
            default: throw new PLIError("ERROR", f + " of a complex value is not supported");
        }
    }

    /** the character form: p is the precision (FLOAT) or the scale (FIXED) */
    public static String fmtCplx(Object a, int p, int fixed) {
        return fixed != 0 ? Cplx.of(a).formatFixed(p) : Cplx.of(a).format(p);
    }

    public static Object strToCplx(String s) { return Cplx.parse(s); }

    public static void putCplxArr(Object f, PArr a, int p, int fixed) {
        for (int i = 0; i < a.size; i++) ((PFile) f).listItem(fmtCplx(a.o[i], p, fixed));
    }

    /** PUT EDIT of a complex value: the real part, then the imaginary part */
    public static void editCplx(Object f, Object a) {
        Cplx z = Cplx.of(a);
        editD(f, z.re);
        editD(f, z.im);
    }

    public static void editCplxArr(Object f, PArr a, int p, int fixed) {
        for (int i = 0; i < a.size; i++) editCplx(f, a.o[i]);
    }

    // ------------------------------------------------------------ PICTURE

    public static String picEdit(BigDecimal v, String pic) { return Pic.of(pic).edit(v); }

    public static String picEditF(double v, String pic) { return Pic.of(pic).edit(v); }

    public static BigDecimal picFit(BigDecimal v, String pic) { return Pic.of(pic).fit(v); }

    public static String picCheck(String s, String pic) { return Pic.of(pic).check(s); }

    public static void putPicB(Object f, BigDecimal v, String pic) { ((PFile) f).listItem(Pic.of(pic).edit(v)); }

    public static void putPicD(Object f, double v, String pic) { ((PFile) f).listItem(Pic.of(pic).edit(v)); }

    public static void putPicArr(Object f, PArr a, String pic) {
        for (int i = 0; i < a.size; i++)
            if (a.b != null) putPicB(f, a.b[i], pic);
            else putPicD(f, a.d[i], pic);
    }

    /** PUT EDIT of a pictured value: A format gives the edited characters, other items the number */
    public static void editPicB(Object fo, BigDecimal v, String pic) {
        PFile f = (PFile) fo;
        String c = f.nextData();
        if (c.charAt(0) == 'A') {
            int[] w = widths(c);
            String s = Pic.of(pic).edit(v);
            f.emit(w.length == 0 ? s : fitLeft(s, w[0]));
            return;
        }
        unread(f);
        editNumber(f, v, 0, false);
    }

    public static void editPicD(Object fo, double v, String pic) {
        PFile f = (PFile) fo;
        String c = f.nextData();
        if (c.charAt(0) == 'A') {
            int[] w = widths(c);
            String s = Pic.of(pic).edit(v);
            f.emit(w.length == 0 ? s : fitLeft(s, w[0]));
            return;
        }
        unread(f);
        editNumber(f, null, v, true);
    }

    public static void editPicArr(Object f, PArr a, String pic) {
        for (int i = 0; i < a.size; i++)
            if (a.b != null) editPicB(f, a.b[i], pic);
            else editPicD(f, a.d[i], pic);
    }

    /** give back the data format item just taken, so it is used for the next value */
    static void unread(PFile f) {
        f.fpos--;
        if (f.fpos < 0) f.fpos = f.fmt.length - 1;
        f.count--;
    }

    static Pic fmtPic(String c) { return Pic.of(c.substring(1).replace(';', ',')); }

    public static String substrAssignBit(String t, long i, long n, String v) {
        if (i < 1 || n < 0 || i - 1 + n > t.length()) {
            strRangeGoOn("SUBSTR pseudovariable (" + i + ", " + n + ") on bit string of length " + t.length());
            long a = Math.max(i, 1), e = Math.min(i - 1 + Math.max(n, 0), t.length());
            if (a > e) return t;
            i = a;
            n = e - a + 1;
        }
        String f = v.length() >= n ? v.substring(0, (int) n) : v + "0".repeat((int) n - v.length());
        return t.substring(0, (int) i - 1) + f + t.substring((int) (i - 1 + n));
    }

    public static String substrAssignBit2(String t, long i, String v) {
        return substrAssignBit(t, i, t.length() - i + 1, v);
    }

    public static String substrAssign2(String t, long i, String v) {
        return substrAssign(t, i, t.length() - i + 1, v);
    }

    public static long index(String s, String t) {
        if (t.isEmpty()) return 0;
        return s.indexOf(t) + 1;
    }

    /** INDEX(s, find, start): the search starts at position start */
    public static long indexFrom(String s, String t, long start) {
        if (start < 1 || start > s.length() + 1) return 0;
        if (t.isEmpty()) return 0;
        return s.indexOf(t, (int) start - 1) + 1;
    }

    /** VERIFY(s, chars, start) */
    public static long verifyFrom(String s, String t, long start) {
        if (start < 1 || start > s.length() + 1) return 0;
        for (int i = (int) start - 1; i < s.length(); i++) if (t.indexOf(s.charAt(i)) < 0) return i + 1;
        return 0;
    }

    public static long verify(String s, String t) {
        for (int i = 0; i < s.length(); i++) if (t.indexOf(s.charAt(i)) < 0) return i + 1;
        return 0;
    }

    public static String trim(String s) {
        int a = 0, b = s.length();
        while (a < b && s.charAt(a) == ' ') a++;
        while (b > a && s.charAt(b - 1) == ' ') b--;
        return s.substring(a, b);
    }

    public static String ltrim(String s) {
        int a = 0;
        while (a < s.length() && s.charAt(a) == ' ') a++;
        return s.substring(a);
    }

    public static String rtrim(String s) {
        int b = s.length();
        while (b > 0 && s.charAt(b - 1) == ' ') b--;
        return s.substring(0, b);
    }

    public static String upper(String s) { return s.toUpperCase(Locale.ROOT); }

    public static String lower(String s) { return s.toLowerCase(Locale.ROOT); }

    public static String translate(String s, String to, String from) {
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            int k = from.indexOf(c);
            if (k >= 0) c = k < to.length() ? to.charAt(k) : ' ';
            sb.append(c);
        }
        return sb.toString();
    }

    public static String reverse(String s) { return new StringBuilder(s).reverse().toString(); }

    public static String repeat(String s, long n) { return n < 0 ? s : s.repeat((int) n + 1); }

    public static String copy(String s, long n) { return n <= 0 ? "" : s.repeat((int) n); }

    public static String left(String s, long n) { return fitChar(s, (int) n); }

    /** LEFT(s, n, pad): s at the left of n characters, padded on the right with pad */
    public static String left(String s, long n, String pad) {
        int k = (int) Math.max(n, 0);
        if (s.length() >= k) return s.substring(0, k);
        return s + padChar(pad).repeat(k - s.length());
    }

    public static String right(String s, long n) { return right(s, n, " "); }

    /** RIGHT(s, n, pad): s at the right of n characters, padded on the left with pad */
    public static String right(String s, long n, String pad) {
        int k = (int) Math.max(n, 0);
        if (s.length() >= k) return s.substring(s.length() - k);
        return padChar(pad).repeat(k - s.length()) + s;
    }

    public static String center(String s, long n) { return center(s, n, " "); }

    /** CENTER (CENTERLEFT): an odd padding character goes on the right, so s leans left */
    public static String center(String s, long n, String pad) {
        return centered(s, n, pad, false);
    }

    /** CENTERRIGHT: an odd padding character goes on the left */
    public static String centerright(String s, long n, String pad) {
        return centered(s, n, pad, true);
    }

    private static String centered(String s, long n, String pad, boolean leanRight) {
        int k = (int) Math.max(n, 0);
        if (s.length() >= k) {
            int off = (s.length() - k + (leanRight ? 1 : 0)) / 2;
            return s.substring(off, off + k);
        }
        int extra = k - s.length();
        int padL = (extra + (leanRight ? 1 : 0)) / 2;
        String p = padChar(pad);
        return p.repeat(padL) + s + p.repeat(extra - padL);
    }

    private static String padChar(String pad) {
        return pad.isEmpty() ? " " : pad.substring(0, 1);
    }

    /** TRIM(s, y, z): the characters in y are removed from the left of s, those in z from the right */
    public static String trim3(String s, String y, String z) {
        int a = 0, b = s.length();
        while (a < b && y.indexOf(s.charAt(a)) >= 0) a++;
        while (b > a && z.indexOf(s.charAt(b - 1)) >= 0) b--;
        return s.substring(a, b);
    }

    /** INDEXR(s, t): where the last occurrence of t in s starts; 0 if none */
    public static long indexr(String s, String t) {
        return indexrFrom(s, t, s.length());
    }

    /** INDEXR(s, t, n): the search goes leftward, from an occurrence starting at position n */
    public static long indexrFrom(String s, String t, long n) {
        if (t.isEmpty() || s.isEmpty() || n < 1 || n > s.length()) return 0;
        return s.lastIndexOf(t, (int) n - 1) + 1;
    }

    public static double atanh(double x) {
        return 0.5 * Math.log((1 + x) / (1 - x));
    }

    // ------------------------------------------------------------- arithmetic

    static RuntimeException zeroDiv() {
        return signal("ZERODIVIDE", "division by zero");
    }

    private static boolean noZdiv() { return Conds.disabled("ZERODIVIDE"); }

    public static BigDecimal divB(BigDecimal a, BigDecimal b) {
        if (b.signum() == 0) {
            if (noZdiv()) return BigDecimal.ZERO;
            throw zeroDiv();
        }
        return a.divide(b, DIV_SCALE, RoundingMode.DOWN);
    }

    public static double divD(double a, double b) {
        if (b == 0) {
            if (noZdiv()) return a / b;
            throw zeroDiv();
        }
        double r = a / b;
        if (Double.isInfinite(r) && !Double.isInfinite(a)) return overflow(r);
        if (r == 0 && a != 0 && !Double.isInfinite(b)) return underflow();
        return r;
    }

    // FIXEDOVERFLOW and OVERFLOW / UNDERFLOW of the arithmetic operators

    static long fofl(long wrapped) {
        if (Conds.disabled("FIXEDOVERFLOW")) return wrapped;
        throw signal("FIXEDOVERFLOW", "the result of fixed-point arithmetic is too large");
    }

    public static long addL(long a, long b) {
        long r = a + b;
        if (((a ^ r) & (b ^ r)) < 0) return fofl(r);
        return r;
    }

    public static long subL(long a, long b) {
        long r = a - b;
        if (((a ^ b) & (a ^ r)) < 0) return fofl(r);
        return r;
    }

    public static long mulL(long a, long b) {
        long hi = Math.multiplyHigh(a, b), r = a * b;
        if ((hi != 0 || r < 0) && (hi != -1 || r >= 0)) return fofl(r);
        return r;
    }

    static double overflow(double r) {
        if (Conds.disabled("OVERFLOW")) return r;
        throw signal("OVERFLOW", "the result of floating-point arithmetic is too large");
    }

    /** UNDERFLOW: raised when an ON-unit is established for it; the result is 0 */
    static double underflow() {
        if (onUnits.get().get("UNDERFLOW") != null && !Conds.disabled("UNDERFLOW")) {
            CondInfo ci = new CondInfo("UNDERFLOW", oncodeOf("UNDERFLOW", null, false));
            invokeUnit("UNDERFLOW", ci);
        }
        return 0;
    }

    public static double addD(double a, double b) {
        double r = a + b;
        if (Double.isInfinite(r) && !Double.isInfinite(a) && !Double.isInfinite(b)) return overflow(r);
        return r;
    }

    public static double subD(double a, double b) {
        double r = a - b;
        if (Double.isInfinite(r) && !Double.isInfinite(a) && !Double.isInfinite(b)) return overflow(r);
        return r;
    }

    public static double mulD(double a, double b) {
        double r = a * b;
        if (Double.isInfinite(r) && !Double.isInfinite(a) && !Double.isInfinite(b)) return overflow(r);
        if (r == 0 && a != 0 && b != 0) return underflow();
        return r;
    }

    public static long divL(long a, long b) {
        if (b == 0) {
            if (noZdiv()) return 0;
            throw zeroDiv();
        }
        return a / b;
    }

    public static long modL(long a, long b) {
        if (b == 0) {
            if (noZdiv()) return 0;
            throw zeroDiv();
        }
        return Math.floorMod(a, b);
    }

    public static double modD(double a, double b) {
        if (b == 0) {
            if (noZdiv()) return Double.NaN;
            throw zeroDiv();
        }
        return a - b * Math.floor(a / b);
    }

    public static BigDecimal modB(BigDecimal a, BigDecimal b) {
        if (b.signum() == 0) {
            if (noZdiv()) return BigDecimal.ZERO;
            throw zeroDiv();
        }
        BigDecimal r = a.remainder(b);
        if (r.signum() != 0 && r.signum() != b.signum()) r = r.add(b);
        return r;
    }

    public static long remL(long a, long b) {
        if (b == 0) {
            if (noZdiv()) return 0;
            throw zeroDiv();
        }
        return a % b;
    }

    public static long powL(long a, long n) {
        if (n < 0) {
            if (a == 0) {
                if (noZdiv()) return 0;
                throw zeroDiv();
            }
            if (a == 1) return 1;
            if (a == -1) return (n % 2 == 0) ? 1 : -1;
            return 0;
        }
        long r = 1;
        boolean ofl = false;
        while (n > 0) {
            if ((n & 1) != 0) {
                long hi = Math.multiplyHigh(r, a), x = r * a;
                if ((hi != 0 || x < 0) && (hi != -1 || x >= 0)) ofl = true;
                r = x;
            }
            n >>= 1;
            if (n > 0) {
                long hi = Math.multiplyHigh(a, a), x = a * a;
                if ((hi != 0 || x < 0) && (hi != -1 || x >= 0)) ofl = true;
                a = x;
            }
        }
        return ofl ? fofl(r) : r;
    }

    public static BigDecimal powB(BigDecimal a, long n) {
        if (n >= 0) return a.pow((int) n);
        BigDecimal p = a.pow((int) -n);
        if (p.signum() == 0) {
            if (noZdiv()) return BigDecimal.ZERO;
            throw zeroDiv();
        }
        return BigDecimal.ONE.divide(p, DIV_SCALE, RoundingMode.DOWN);
    }

    public static double powD(double a, double b) {
        if (a == 0 && b < 0) {
            if (noZdiv()) return Math.pow(a, b);
            throw zeroDiv();
        }
        double r = Math.pow(a, b);
        if (Double.isInfinite(r) && !Double.isInfinite(a) && !Double.isInfinite(b)) return overflow(r);
        return r;
    }

    public static double roundD(double v, long n) {
        if (Double.isNaN(v) || Double.isInfinite(v)) return v;
        return BigDecimal.valueOf(v).setScale((int) n, RoundingMode.HALF_UP).doubleValue();
    }

    public static BigDecimal roundB(BigDecimal v, long n) {
        return v.setScale((int) n, RoundingMode.HALF_UP);
    }

    public static long roundL(long v, long n) {
        if (n >= 0) return v;
        return BigDecimal.valueOf(v).setScale((int) n, RoundingMode.HALF_UP).longValue();
    }

    public static long floorB(BigDecimal v) { return v.setScale(0, RoundingMode.FLOOR).longValue(); }

    public static long ceilB(BigDecimal v) { return v.setScale(0, RoundingMode.CEILING).longValue(); }

    public static long truncB(BigDecimal v) { return v.setScale(0, RoundingMode.DOWN).longValue(); }

    public static double truncD(double v) { return v < 0 ? Math.ceil(v) : Math.floor(v); }

    public static double sqrt(double v) {
        if (v < 0) throw signal("ERROR", "SQRT of negative number " + v);
        return Math.sqrt(v);
    }

    public static double log(double v) {
        if (v <= 0) throw signal("ERROR", "LOG of non-positive number " + v);
        return Math.log(v);
    }

    public static double log10(double v) {
        if (v <= 0) throw signal("ERROR", "LOG10 of non-positive number " + v);
        return Math.log10(v);
    }

    public static double log2(double v) {
        if (v <= 0) throw signal("ERROR", "LOG2 of non-positive number " + v);
        return Math.log(v) / Math.log(2);
    }

    public static long sumL(PArr a) { long s = 0; for (long x : a.l) s += x; return s; }

    public static double sumD(PArr a) { double s = 0; for (double x : a.d) s += x; return s; }

    public static BigDecimal sumB(PArr a) { BigDecimal s = BigDecimal.ZERO; for (BigDecimal x : a.b) s = s.add(x); return s; }

    public static long sumBits(PArr a) { long s = 0; for (String x : a.s) s += bitToLong(x); return s; }

    public static long prodBits(PArr a) { long s = 1; for (String x : a.s) s *= bitToLong(x); return s; }

    public static Object sumC(PArr a) { Cplx s = Cplx.ZERO; for (Object x : a.o) s = s.add(Cplx.of(x)); return s; }

    public static Object prodC(PArr a) { Cplx s = new Cplx(1, 0); for (Object x : a.o) s = s.mul(Cplx.of(x)); return s; }

    public static long prodL(PArr a) { long s = 1; for (long x : a.l) s *= x; return s; }

    public static double prodD(PArr a) { double s = 1; for (double x : a.d) s *= x; return s; }

    public static BigDecimal prodB(PArr a) { BigDecimal s = BigDecimal.ONE; for (BigDecimal x : a.b) s = s.multiply(x); return s; }

    // ---------------------------------------------------------- misc builtins

    public static String date() { return LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyMMdd")); }

    public static String time() { return LocalDateTime.now().format(DateTimeFormatter.ofPattern("HHmmssSSS")); }

    public static String datetime() {
        return LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMddHHmmssSSS"));
    }

    static java.util.Random rng = new java.util.Random();

    public static double random() { return rng.nextDouble(); }

    public static double randomSeed(long seed) {
        rng = new java.util.Random(seed);
        return rng.nextDouble();
    }

    // ======================================================= storage management

    public static Ctl newCtl(String name) { return new Ctl(name); }

    public static Rec newRec(int n, String name) { return new Rec(n, name); }

    /**
     * The storage of member idx of the based variable a pointer refers to; c is the expected
     * class of that storage (a cell array class or PArr).
     */
    public static Object member(Object p, int idx, Class<?> c, String var) {
        if (p == null) throw signal("ERROR", "reference to " + var + " through a NULL pointer");
        if (p instanceof Ptr) return Ptrs.deref((Ptr) p, idx, c, var);
        Object o;
        if (p instanceof Rec) {
            Rec r = (Rec) p;
            if (r.freed) throw signal("ERROR", "reference to " + var + " after its storage was freed");
            if (idx >= r.m.length) throw signal("ERROR", "pointer used for " + var + " refers to an allocation of " + r.name
                    + ", which has a different layout");
            o = r.m[idx];
        } else if (idx == 0) {
            o = p;
        } else {
            throw signal("ERROR", "pointer used for " + var + " does not refer to a structure");
        }
        if (!c.isInstance(o)) {
            String what = p instanceof Rec ? "an allocation of " + ((Rec) p).name : "a variable";
            throw signal("ERROR", "pointer used for " + var + " refers to " + what + " of a different type");
        }
        return o;
    }

    /** FREE of a based variable. */
    public static void free(Object p, String var) {
        if (p == null) throw signal("ERROR", "FREE " + var + ": the pointer is NULL");
        if (!(p instanceof Rec) || ((Rec) p).view) throw signal("ERROR", "FREE " + var + ": the pointer does not refer to allocated storage");
        Rec r = (Rec) p;
        if (r.freed) throw signal("ERROR", "FREE " + var + ": the storage was already freed");
        r.freed = true;
        Ptrs.forget(r);
        if (r.area != null) {
            synchronized (r.area) {
                r.area.used -= r.bytes;
                r.area.recs.remove(r);
            }
        }
    }

    /** comparison of two pointers: 0 if equal */
    public static int ptrCmp(Object a, Object b) { return Ptrs.cmp(a, b); }

    public static Object newArea(long size) { return new Area(size, false); }

    public static Object emptyArea() { return new Area(0, true); }

    /** AREA assignment; only the value of EMPTY() can be assigned. Returns the target area. */
    public static Object areaAssign(Object src, Object target) {
        Area t = (Area) target;
        if (src != t) t.empty();
        return t;
    }

    public static void areaAlloc(Object area, Rec r, long bytes) { areaAlloc(area, r, bytes, ""); }

    /** ALLOCATE ... IN(name): name is what ONAREA gives if there is no room */
    public static void areaAlloc(Object area, Rec r, long bytes, String name) {
        Area a = (Area) area;
        if (a == null) throw signal("ERROR", "ALLOCATE ... IN: the AREA is not allocated");
        synchronized (a) {
            if (a.used + bytes > a.size) {
                CondInfo ci = new CondInfo("AREA", oncodeOf("AREA", null, false));
                ci.onarea = name;
                pendingInfo.set(ci);
                RuntimeException e = signal("AREA", "no room in an AREA of " + a.size + " bytes ("
                        + (a.size - a.used) + " free) to allocate " + r.name + " (" + bytes + " bytes)");
                if (a.used + bytes > a.size) throw e; // the ON-unit did not make room
            }
            a.used += bytes;
            a.recs.add(r);
            r.area = a;
            r.bytes = bytes;
        }
    }

    // ================================================================ tasking

    public static Object newEvent() { return new Event(); }

    public static Object newTask() { return new Task(); }

    static final Object EVLOCK = new Object();
    /** threads running PL/I code */
    static int live = 1;
    /** the event sets that threads are blocked on in WAIT */
    static final java.util.List<Waiter> waiters = new java.util.ArrayList<>();

    static final class Waiter {
        final java.util.List<Event> evs;
        final long need;

        Waiter(java.util.List<Event> evs, long need) {
            this.evs = evs;
            this.need = need;
        }

        boolean satisfied() {
            long done = 0;
            for (Event e : evs) if (e.complete) done++;
            return done >= need;
        }
    }

    static Event event(Object e) {
        if (!(e instanceof Event)) throw signal("ERROR", "not an EVENT");
        return (Event) e;
    }

    static Task task(Object t) {
        if (!(t instanceof Task)) throw signal("ERROR", "not a TASK");
        return (Task) t;
    }

    public static int completion(Object e) { return event(e).complete ? 1 : 0; }

    public static void setCompletion(Object e, int v) {
        Event ev = event(e);
        if (ev.active) throw signal("ERROR", "the completion of an EVENT cannot be set while its task is running");
        synchronized (EVLOCK) {
            ev.complete = v != 0;
            EVLOCK.notifyAll();
        }
    }

    public static long status(Object e) { return event(e).status; }

    /** start of a record I/O statement with EVENT(e) */
    public static void ioBegin(Object e) {
        Event ev = event(e);
        if (ev.active || ev.ioPending)
            throw signal("ERROR", "the EVENT of a record I/O statement is still in use (by a task, or by I/O not yet waited for)");
        synchronized (EVLOCK) {
            ev.complete = false;
        }
        ev.status = 0;
        ev.ioPending = true;
        ev.ioCond = ev.ioMsg = null;
        ioEvent.set(ev);
    }

    public static void ioEnd() { ioEvent.remove(); }

    /** the record I/O statement with EVENT ended with t: null if its condition is kept for WAIT, else t to throw */
    public static Throwable ioFail(Throwable t) {
        ioEvent.remove();
        return t instanceof IoDeferred ? null : t;
    }

    /** READ FILE(f) IGNORE(n): n records are read and not used */
    public static void readIgnore(Object fo, long n) {
        PFile f = ready(fo, PFile.RECORD | PFile.INPUT, "READ");
        f.need(PFile.RECORD, "READ");
        for (long i = 0; i < n; i++) if (f.read(null, new String[] {""}) == null) return;
    }

    public static void setStatus(Object e, long v) { event(e).status = v; }

    public static long priority(Object t) { return task(t).priority; }

    /** PRIORITY() with no argument: the current task's priority */
    public static long priorityOfCurrent() {
        Task t = currentTask.get();
        return t == null ? 0 : t.priority;
    }

    public static void setPriority(Object t, long v) {
        Task k = task(t);
        k.priority = v;
        Thread th = k.thread;
        if (th != null) th.setPriority(javaPriority(v));
    }

    static int javaPriority(long p) {
        return (int) Math.max(Thread.MIN_PRIORITY, Math.min(Thread.MAX_PRIORITY, Thread.NORM_PRIORITY + p));
    }

    /** start of a PUT statement in a program that uses tasks: lines of different tasks do not mix */
    public static void putBegin() {
        if (!OUT.isHeldByCurrentThread()) OUT.lock();
    }

    public static void putEnd() {
        while (OUT.isHeldByCurrentThread()) OUT.unlock();
    }

    /**
     * CALL ... TASK / EVENT / PRIORITY, and ATTACH: run procedure method of the program class
     * in a new thread. args are the argument storages (cells and PArrs).
     */
    public static void attach(Class<?> cls, String method, Object[] args, Object taskVar, Object eventVar, long prio,
                              int hasPrio, String procName) {
        java.lang.reflect.Method m = null;
        for (java.lang.reflect.Method x : cls.getMethods()) if (x.getName().equals(method)) m = x;
        if (m == null) throw signal("ERROR", "internal: cannot find procedure " + procName);
        Task tk = taskVar != null ? task(taskVar) : new Task();
        Event ev = eventVar != null ? event(eventVar) : null;
        Thread prev = tk.thread;
        if (prev != null && prev.isAlive()) throw signal("ERROR", "the TASK variable used to start " + procName + " is already active");
        if (ev != null && ev.active) throw signal("ERROR", "the EVENT variable used to start " + procName + " is already active");
        Task parent = currentTask.get();
        tk.priority = hasPrio != 0 ? prio : (parent == null ? 0 : parent.priority);
        tk.name = procName;
        synchronized (EVLOCK) {
            tk.done.complete = false;
            tk.done.active = true;
            if (ev != null) {
                ev.complete = false;
                ev.active = true;
                ev.status = 0;
            }
            live++;
        }
        final java.lang.reflect.Method meth = m;
        // as large a stack as the main program gets, so deep recursion behaves the same in a task
        Thread th = new Thread(null, () -> runTask(meth, args, tk, ev), "pli-task-" + procName, 64L << 20);
        th.setDaemon(true); // when the main procedure ends, its tasks end too
        th.setPriority(javaPriority(tk.priority));
        tk.thread = th;
        th.start();
    }

    static void runTask(java.lang.reflect.Method m, Object[] args, Task tk, Event ev) {
        currentTask.set(tk);
        long status = 0;
        try {
            m.invoke(null, args);
        } catch (InvocationTargetException e) {
            Throwable c = e.getCause();
            if (c instanceof StopSignal) {
                putEnd();
                closeAll(0);
                System.exit(taskFailed ? 3 : 0); // STOP in any task ends the whole program
            }
            putEnd();
            taskFailed = true;
            report(c, tk.name);
            status = 1;
        } catch (ReflectiveOperationException e) {
            putEnd();
            taskFailed = true;
            System.err.println("internal error: cannot start task " + tk.name + ": " + e);
            status = 1;
        } finally {
            putEnd();
            synchronized (EVLOCK) {
                if (ev != null) {
                    if (ev.status == 0) ev.status = status;
                    ev.active = false;
                    ev.complete = true;
                }
                tk.done.active = false;
                tk.done.complete = true;
                live--;
                EVLOCK.notifyAll();
            }
        }
    }

    /**
     * WAIT (e1, e2, ...) (n): wait until n of the events are complete (all of them when n &lt; 0).
     * An item can be an EVENT or an array of EVENTs.
     */
    public static void waitFor(Object[] items, long n) {
        java.util.List<Event> evs = new java.util.ArrayList<>();
        for (Object o : items) {
            if (o instanceof PArr) {
                for (Object x : ((PArr) o).o) evs.add(event(x));
            } else {
                evs.add(event(o));
            }
        }
        // record I/O with EVENT: the operation is over; the WAIT completes the event and raises its condition
        for (Event e : evs) {
            if (!e.ioPending) continue;
            e.ioPending = false;
            String c = e.ioCond, m = e.ioMsg;
            CondInfo ci = (CondInfo) e.ioInfo;
            e.ioCond = e.ioMsg = null;
            e.ioInfo = null;
            synchronized (EVLOCK) {
                e.complete = true;
                e.status = c == null ? 0 : 1;
                EVLOCK.notifyAll();
            }
            if (c == null) continue;
            if (m != null) {
                pendingInfo.set(ci);
                throw signal(c, m);
            }
            if (!invokeUnit(c, ci)) {
                String what = c.indexOf(':') > 0 ? baseCond(c) + "(" + c.substring(c.indexOf(':') + 1) + ")" : c;
                throw signal("ERROR", what + " condition raised by a record I/O statement with the EVENT option,"
                        + " and no ON-unit is established for it");
            }
        }
        long need = n < 0 || n > evs.size() ? evs.size() : n;
        out.flush();
        boolean deadlock = false;
        Waiter me = new Waiter(evs, need);
        synchronized (EVLOCK) {
            waiters.add(me);
            try {
                while (true) {
                    if (me.satisfied()) break;
                    // deadlock: every running thread is in WAIT and none of them can go on
                    boolean anyCanRun = waiters.size() < live || callbacksMade; // a callback may complete it
                    for (Waiter w : waiters) if (w.satisfied()) anyCanRun = true;
                    if (!anyCanRun) {
                        deadlock = true;
                        break;
                    }
                    try {
                        EVLOCK.wait();
                    } catch (InterruptedException ie) {
                        throw new StopSignal();
                    }
                }
            } finally {
                waiters.remove(me);
            }
        }
        if (deadlock) throw signal("ERROR", "WAIT can never end: every running task is waiting for an EVENT"
                + " that no task will complete");
    }

    /** WAIT THREAD(t) */
    public static void waitTask(Object t) {
        waitFor(new Object[] {task(t).done}, -1);
    }

    /** DELAY (milliseconds) */
    public static void delay(long ms) {
        out.flush();
        try {
            Thread.sleep(Math.max(0, ms));
        } catch (InterruptedException e) {
            throw new StopSignal();
        }
    }
}
