package pli.ide;

import com.sun.jdi.*;
import com.sun.jdi.connect.Connector;
import com.sun.jdi.connect.ListeningConnector;
import com.sun.jdi.event.*;
import com.sun.jdi.request.*;
import pli.compiler.DebugInfo;

import javax.swing.SwingUtilities;
import java.util.*;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/**
 * Debugs a PL/I program running in another JVM, through the Java debug interface: breakpoints,
 * stepping by statement, pausing, the call stack of PL/I procedures, and the values of PL/I
 * variables (shown by pli.runtime.Dbg in the program, from the compiler's DebugInfo).
 * Listener methods are called on the Swing event thread.
 */
final class Debugger {
    interface Listener {
        /** the program stopped: frames[0] is where; reason says why */
        void paused(List<Frame> frames, String reason);
        void resumed();
        /** the program ended, or the connection to it was lost */
        void ended();
        void message(String text, boolean error);
    }

    /** a frame of a PL/I procedure or ON-unit */
    static final class Frame {
        final int index;
        final String proc, file, className, method;
        final int line;

        Frame(int index, String proc, String file, int line, String className, String method) {
            this.index = index;
            this.proc = proc;
            this.file = file;
            this.line = line;
            this.className = className;
            this.method = method;
        }
    }

    /** a node of the variables tree */
    static final class Var {
        final String name, type;
        String value;
        /** a structure: its members; an array: its elements, loaded when asked for (see elements) */
        final List<Var> children = new ArrayList<>();
        /** for an array: the storage and how to show its elements */
        ObjectReference storage;
        String format, shape;
        int size;
        /** the key that identifies it from one stop to the next (to show what changed) */
        final String key;

        Var(String name, String type, String value, String key) {
            this.name = name;
            this.type = type;
            this.value = value;
            this.key = key;
        }

        boolean isArray() { return storage != null && size > 0; }

        @Override
        public String toString() { return name + " = " + value; }
    }

    private static final String[] EXCLUDE = {"pli.runtime.*", "java.*", "javax.*", "jdk.*", "sun.*", "com.sun.*"};
    private static final int MAX_ELEMENTS = 1000;

    private final DebugInfo info;
    private final Listener listener;
    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "pli-debugger");
        t.setDaemon(true);
        return t;
    });
    private ListeningConnector connector;
    private Map<String, Connector.Argument> connArgs;
    private volatile VirtualMachine vm;
    private volatile ThreadReference pausedThread;
    private volatile boolean disposed;
    /** a breakpoint's condition (a watch expression, or null) and hit count (stop from that hit on; 0: always) */
    static final class BpSpec {
        final String condition;
        final int hits;
        /** a logpoint's message ({expressions} in it are evaluated), or null: a breakpoint that stops */
        final String log;

        BpSpec(String condition, int hits) { this(condition, hits, null); }

        BpSpec(String condition, int hits, String log) {
            this.condition = condition == null || condition.isBlank() ? null : condition.trim();
            this.hits = Math.max(0, hits);
            this.log = log == null || log.isBlank() ? null : log;
        }

        boolean plain() { return condition == null && hits <= 1 && log == null; }

        boolean logpoint() { return log != null; }

        @Override
        public boolean equals(Object o) {
            if (!(o instanceof BpSpec)) return false;
            BpSpec b = (BpSpec) o;
            return Objects.equals(condition, b.condition) && hits == b.hits && Objects.equals(log, b.log);
        }

        @Override
        public int hashCode() { return Objects.hash(condition, hits, log); }

        /** "when N > 3, from the 2nd hit" (a logpoint: "logs 'I = {I}' when ...") */
        String describe() {
            String c = condition == null ? "" : "when " + condition;
            String h = hits > 1 ? "from hit " + hits : "";
            String w = c.isEmpty() ? h : h.isEmpty() ? c : c + ", " + h;
            return log == null ? w : "logs \"" + log + "\"" + (w.isEmpty() ? "" : " " + w);
        }
    }

    private static final BpSpec PLAIN = new BpSpec(null, 0);

    /** breakpoints by source file: line numbers and their conditions */
    private final Map<String, Map<Integer, BpSpec>> breakpoints = new HashMap<>();
    /** how many times each conditional breakpoint ("file:line") was hit with its condition true */
    private final Map<String, Integer> hitCounts = new HashMap<>();
    /** a one-time stop (Run to Cursor): file and line */
    private String tempFile;
    private int tempLine;
    private final List<BreakpointRequest> tempRequests = new ArrayList<>();
    private volatile boolean pauseRequested;

    Debugger(DebugInfo info, Listener listener) {
        this.info = info;
        this.listener = listener;
    }

    // ================================================================ connecting

    /** start listening for the program; returns the address to give its -agentlib:jdwp */
    String listen() throws Exception {
        for (Connector c : Bootstrap.virtualMachineManager().listeningConnectors())
            if (c.name().equals("com.sun.jdi.SocketListen")) connector = (ListeningConnector) c;
        if (connector == null) throw new IllegalStateException("this Java runtime has no socket debugging connector");
        connArgs = connector.defaultArguments();
        connArgs.get("port").setValue("0");
        if (connArgs.containsKey("localAddress")) connArgs.get("localAddress").setValue("127.0.0.1");
        if (connArgs.containsKey("timeout")) connArgs.get("timeout").setValue("30000");
        return connector.startListening(connArgs);
    }

    /** wait (in the background) for the program to connect, then let it run */
    void accept() {
        Thread t = new Thread(() -> {
            try {
                vm = connector.accept(connArgs);
                try {
                    connector.stopListening(connArgs);
                } catch (Exception ignored) {
                    // already stopped
                }
                setup();
                vm.resume();
                eventLoop();
            } catch (Exception e) {
                if (!disposed) ui(() -> listener.message("Debugger: cannot connect to the program: " + e, true));
                ui(listener::ended);
            }
        }, "pli-debugger-events");
        t.setDaemon(true);
        t.start();
    }

    private void setup() {
        EventRequestManager erm = vm.eventRequestManager();
        for (String cn : info.classes.keySet()) {
            ClassPrepareRequest r = erm.createClassPrepareRequest();
            r.addClassFilter(cn);
            r.setSuspendPolicy(EventRequest.SUSPEND_ALL);
            r.enable();
            for (ReferenceType t : vm.classesByName(cn)) installBreakpoints(t);
        }
        // conditions being raised (the run-time's hook): stop when a chosen one is
        ClassPrepareRequest rr = erm.createClassPrepareRequest();
        rr.addClassFilter("pli.runtime.RT");
        rr.setSuspendPolicy(EventRequest.SUSPEND_ALL);
        rr.enable();
        for (ReferenceType t : vm.classesByName("pli.runtime.RT")) installCondHook(t);
        // a condition nothing handles: stop where it is raised, while the procedure is still there
        ExceptionRequest er = erm.createExceptionRequest(null, true, true);
        for (String x : EXCLUDE) if (!x.equals("pli.runtime.*")) er.addClassExclusionFilter(x);
        er.setSuspendPolicy(EventRequest.SUSPEND_ALL);
        er.enable();
    }

    void dispose() {
        disposed = true;
        worker.shutdownNow();
        try {
            if (connector != null) connector.stopListening(connArgs);
        } catch (Exception ignored) {
            // not listening
        }
        try {
            if (vm != null) vm.dispose();
        } catch (Exception ignored) {
            // already gone
        }
    }

    private static void ui(Runnable r) { SwingUtilities.invokeLater(r); }

    // ================================================================ events

    private void eventLoop() {
        EventQueue q = vm.eventQueue();
        while (!disposed) {
            EventSet set;
            try {
                set = q.remove();
            } catch (InterruptedException e) {
                return;
            } catch (VMDisconnectedException e) {
                ui(listener::ended);
                return;
            }
            boolean resume = true;
            BreakpointEvent pendingBp = null;
            BpSpec pendingSpec = null;
            try {
                for (Event e : set) {
                    if (e instanceof VMDeathEvent || e instanceof VMDisconnectEvent) {
                        ui(listener::ended);
                        return;
                    }
                    if (e instanceof ClassPrepareEvent) {
                        ReferenceType rt = ((ClassPrepareEvent) e).referenceType();
                        if (rt.name().equals("pli.runtime.RT")) installCondHook(rt);
                        else installBreakpoints(rt);
                    } else if (e instanceof BreakpointEvent && ((BreakpointEvent) e).request().getProperty("condHook") != null) {
                        BreakpointEvent b = (BreakpointEvent) e;
                        String why = condStop(b.thread());
                        if (why != null) {
                            clearSteps(b.thread());
                            clearTemp();
                            if (stop(b.thread(), why)) resume = false;
                        }
                    } else if (e instanceof BreakpointEvent) {
                        BreakpointEvent b = (BreakpointEvent) e;
                        boolean temp = tempRequests.contains(b.request());
                        BpSpec spec = temp ? PLAIN : spec(b.request());
                        if (!spec.plain()) {
                            // the condition is evaluated on the worker: this loop must stay free for the events it causes
                            pendingBp = b;
                            pendingSpec = spec;
                            continue;
                        }
                        clearSteps(b.thread());
                        clearTemp();
                        if (stop(b.thread(), temp ? "Stopped at the cursor" : "Breakpoint")) resume = false;
                    } else if (e instanceof MethodEntryEvent) {
                        // stepping into an ON-unit: stop in the first PL/I procedure or ON-unit entered
                        MethodEntryEvent me = (MethodEntryEvent) e;
                        DebugInfo.ClassInfo ci = info.classes.get(me.location().declaringType().name());
                        if (ci != null && ci.procs.containsKey(me.method().name())) {
                            clearSteps(me.thread());
                            if (stop(me.thread(), "Step: into the ON-unit")) resume = false;
                        }
                    } else if (e instanceof StepEvent) {
                        StepEvent s = (StepEvent) e;
                        clearSteps(s.thread());
                        boolean wasPause = pauseRequested;
                        pauseRequested = false;
                        if (wasPause) clearAllSteps();
                        if (stop(s.thread(), wasPause ? "Paused" : "Step")) resume = false;
                    } else if (e instanceof ExceptionEvent) {
                        ExceptionEvent x = (ExceptionEvent) e;
                        if (unhandled(x) && stopUnhandled && !alreadyShown(x)) {
                            clearSteps(x.thread());
                            if (stop(x.thread(), describe(x.exception()))) resume = false;
                        }
                    }
                }
            } catch (VMDisconnectedException e) {
                ui(listener::ended);
                return;
            } catch (RuntimeException e) {
                ui(() -> listener.message("Debugger: " + e, true));
            }
            if (resume && pendingBp != null) {
                // nothing else stopped here: the condition decides
                resume = false;
                conditional(set, pendingBp, pendingSpec);
            }
            if (resume) {
                try {
                    set.resume();
                } catch (VMDisconnectedException e) {
                    ui(listener::ended);
                    return;
                }
            }
        }
    }

    // ================================================================ condition (exception) breakpoints

    /** stop when a condition nothing handles is about to end the program */
    private volatile boolean stopUnhandled = true;
    /** stop when any condition is raised, even one an ON-unit handles */
    private volatile boolean stopAll = false;
    /** the conditions to stop at when they are raised (CONDITION: any programmer-defined one) */
    private volatile Set<String> stopConds = Set.of();
    private BreakpointRequest condHook;
    /** the condition we stopped at being raised with no ON-unit, by thread: its error is not shown again */
    private final Map<ThreadReference, String> raisedUnhandled = new HashMap<>();
    /** where we stopped at a condition being raised: whether an ON-unit will run (stepping goes into it) */
    private final Map<ThreadReference, Boolean> raiseHandled = new HashMap<>();

    /** which conditions stop the program: unhandled ones, all of them, and these ones when they are raised */
    void setConditionBreakpoints(boolean unhandled, boolean all, Set<String> conds) {
        stopUnhandled = unhandled;
        stopAll = all;
        stopConds = Set.copyOf(conds);
        if (vm == null) return;
        worker.execute(() -> {
            try {
                if (condHook != null) {
                    if (stopAll || !stopConds.isEmpty()) condHook.enable();
                    else condHook.disable();
                }
            } catch (VMDisconnectedException ignored) {
                // ended
            }
        });
    }

    private void installCondHook(ReferenceType rt) {
        if (condHook != null) return;
        for (Method m : rt.methodsByName("condRaised")) {
            condHook = vm.eventRequestManager().createBreakpointRequest(m.location());
            condHook.putProperty("condHook", Boolean.TRUE);
            condHook.setSuspendPolicy(EventRequest.SUSPEND_ALL);
            if (stopAll || !stopConds.isEmpty()) condHook.enable();
            return;
        }
    }

    /** the run-time is raising a condition: why to stop for it, or null to go on */
    private String condStop(ThreadReference t) {
        String cond;
        boolean handled;
        try {
            List<Value> args = t.frame(0).getArgumentValues();
            cond = ((StringReference) args.get(0)).value();
            handled = ((BooleanValue) args.get(1)).value();
        } catch (Exception e) {
            return null;
        }
        String base = cond.startsWith("CONDITION") ? cond : cond.replaceAll(":.*", "");
        String shown = cond.startsWith("CONDITION:") ? "CONDITION(" + cond.substring(10) + ")" : cond.startsWith("CONDITION") ? cond : base + (cond.contains(":") ? "(" + cond.substring(cond.indexOf(':') + 1) + ")" : "");
        String earlier;
        synchronized (raisedUnhandled) {
            earlier = raisedUnhandled.get(t);
        }
        // ERROR raised because the condition we just stopped at has no ON-unit: not a new stop, unless an ON-unit takes it
        if (base.equals("ERROR") && earlier != null && !handled) return null;
        boolean chosen = stopAll || stopConds.contains(base) || base.startsWith("CONDITION") && stopConds.contains("CONDITION");
        if (!chosen) return null;
        synchronized (raisedUnhandled) {
            if (handled) raisedUnhandled.remove(t);
            else raisedUnhandled.put(t, base);
            raiseHandled.put(t, handled);
        }
        return shown + " raised" + (handled ? " (an ON-unit will handle it)"
                : base.equals("ERROR") || earlier != null ? " (no ON-unit: the program will end)" : " (no ON-unit: ERROR follows)");
    }

    /** an unhandled condition we already stopped at when it was raised */
    private boolean alreadyShown(ExceptionEvent x) {
        String cond = stringField(x.exception(), x.exception().referenceType(), "condition");
        synchronized (raisedUnhandled) {
            String r = raisedUnhandled.remove(x.thread());
            return r != null && (cond == null || r.equals(cond) || cond.startsWith(r) || r.equals("ERROR"));
        }
    }

    private BpSpec spec(EventRequest r) {
        Object f = r.getProperty("file"), l = r.getProperty("line");
        if (f == null || l == null) return PLAIN;
        synchronized (breakpoints) {
            return breakpoints.getOrDefault(f, Map.of()).getOrDefault(l, PLAIN);
        }
    }

    /** a conditional breakpoint was reached: stop if its condition holds (and the hit count is reached) */
    private void conditional(EventSet set, BreakpointEvent b, BpSpec spec) {
        worker.execute(() -> {
            String where = b.request().getProperty("file") + ":" + b.request().getProperty("line");
            String stopReason = null;
            try {
                boolean holds = true;
                if (spec.condition != null) {
                    List<Frame> fs = frames(b.thread());
                    if (fs.isEmpty()) {
                        holds = false;
                    } else {
                        Scope sc = scope(b.thread(), fs.get(0));
                        try {
                            holds = new WatchEval(env(sc)).test(spec.condition);
                        } catch (WatchEval.Failure x) {
                            stopReason = "Breakpoint: its condition " + spec.condition + " cannot be evaluated: " + x.getMessage();
                        }
                    }
                }
                if (holds && stopReason == null) {
                    int n;
                    synchronized (breakpoints) {
                        n = hitCounts.merge(where, 1, Integer::sum);
                    }
                    if (n >= spec.hits) {
                        if (spec.logpoint()) {
                            logMessage(b.thread(), spec.log);
                        } else {
                            stopReason = "Breakpoint (" + spec.describe() + (spec.hits > 1 || n > 1 ? "; hit " + n : "") + ")";
                        }
                    }
                }
            } catch (VMDisconnectedException x) {
                return;
            } catch (Exception x) {
                stopReason = "Breakpoint: its condition cannot be evaluated: " + x;
            }
            try {
                if (stopReason != null) {
                    clearSteps(b.thread());
                    clearTemp();
                    if (stop(b.thread(), stopReason)) return;
                }
                set.resume();
            } catch (VMDisconnectedException x) {
                // ended
            }
        });
    }

    /** a logpoint was reached: write its message, its {expressions} evaluated, into the program's output */
    private void logMessage(ThreadReference t, String template) throws Exception {
        List<Frame> fs = frames(t);
        WatchEval ev = fs.isEmpty() ? null : new WatchEval(env(scope(t, fs.get(0))));
        String text = interpolate(template, e -> {
            if (ev == null) return "?";
            WatchEval.Result r = ev.evaluate(e);
            return r.error ? "<" + e + ": " + r.value + ">" : unquote(r.value);
        });
        try {
            invoke(t, "log", str(text));
        } catch (Exception x) {
            // the run-time cannot write it: show it beside the output instead
            ui(() -> listener.message(text, false));
        }
    }

    /** a character string's value without its quotes (so 'Ada' logs as Ada) */
    private static String unquote(String v) {
        if (v.length() >= 2 && v.startsWith("'") && v.endsWith("'") && !v.endsWith("'B"))
            return v.substring(1, v.length() - 1).replace("''", "'");
        return v;
    }

    /** text with each {expression} replaced; {{ and }} are braces */
    static String interpolate(String template, java.util.function.Function<String, String> eval) {
        StringBuilder sb = new StringBuilder();
        int i = 0, n = template.length();
        while (i < n) {
            char c = template.charAt(i);
            if (c == '{' && i + 1 < n && template.charAt(i + 1) == '{') {
                sb.append('{');
                i += 2;
            } else if (c == '}' && i + 1 < n && template.charAt(i + 1) == '}') {
                sb.append('}');
                i += 2;
            } else if (c == '{') {
                int close = template.indexOf('}', i + 1);
                if (close < 0) {
                    sb.append(template, i, n);
                    break;
                }
                String e = template.substring(i + 1, close).trim();
                sb.append(e.isEmpty() ? "{}" : eval.apply(e));
                i = close + 1;
            } else {
                sb.append(c);
                i++;
            }
        }
        return sb.toString();
    }

    /** the exception will end the program (it is caught only by the run-time's last-resort handler) */
    private static boolean unhandled(ExceptionEvent x) {
        String type = x.exception().referenceType().name();
        if (type.equals("pli.runtime.GotoSignal") || type.equals("pli.runtime.StopSignal") || type.endsWith("IoDeferred")) return false;
        Location c = x.catchLocation();
        if (c == null) return true;
        String cls = c.declaringType().name(), m = c.method().name();
        return cls.equals("pli.runtime.RT") && (m.equals("start") || m.equals("runTask"));
    }

    private String describe(ObjectReference ex) {
        ReferenceType t = ex.referenceType();
        String cond = stringField(ex, t, "condition");
        String msg = stringField(ex, t, "detailMessage");
        if (cond != null) return "Unhandled condition " + cond + (msg != null && !msg.isEmpty() ? ": " + msg : "");
        String n = t.name();
        if (n.endsWith("ArrayIndexOutOfBoundsException")) return "Unhandled condition ERROR: a subscript is out of range" + (msg != null ? " (" + msg + ")" : "");
        return "Unhandled error: " + n.substring(n.lastIndexOf('.') + 1) + (msg != null ? ": " + msg : "");
    }

    private static String stringField(ObjectReference o, ReferenceType t, String name) {
        Field f = t.fieldByName(name);
        for (ReferenceType s = t; f == null && s instanceof ClassType && ((ClassType) s).superclass() != null; ) {
            s = ((ClassType) s).superclass();
            f = s.fieldByName(name);
        }
        if (f == null) return null;
        Value v = o.getValue(f);
        return v instanceof StringReference ? ((StringReference) v).value() : null;
    }

    /** stop in thread t, if it is in a PL/I procedure; false if it is not (then it goes on) */
    private boolean stop(ThreadReference t, String reason) {
        List<Frame> frames = frames(t);
        if (frames.isEmpty()) return false;
        pausedThread = t;
        // on the worker (it invokes a method in the program): the output first, then the stop
        worker.execute(() -> {
            try {
                invoke(t, "flush");
            } catch (Exception ignored) {
                // its output stays buffered
            }
            ui(() -> listener.paused(frames, reason));
        });
        return true;
    }

    private List<Frame> frames(ThreadReference t) {
        List<Frame> out = new ArrayList<>();
        try {
            List<StackFrame> fs = t.frames();
            for (int i = 0; i < fs.size(); i++) {
                Location loc = fs.get(i).location();
                String cn = loc.declaringType().name();
                DebugInfo.ClassInfo ci = info.classes.get(cn);
                if (ci == null) continue;
                DebugInfo.ProcInfo pi = ci.procs.get(loc.method().name());
                if (pi == null) continue;
                Object[] src = ci.source(loc.lineNumber());
                out.add(new Frame(i, pi.name, (String) src[0], (Integer) src[1], cn, loc.method().name()));
            }
        } catch (IncompatibleThreadStateException e) {
            // not suspended
        }
        return out;
    }

    // ================================================================ breakpoints

    /** the breakpoints of a source file (replacing those it had) */
    void setBreakpoints(String file, Set<Integer> lines) {
        Map<Integer, BpSpec> m = new TreeMap<>();
        for (int l : lines) m.put(l, PLAIN);
        setBreakpoints(file, m);
    }

    /** the breakpoints of a source file, with their conditions (replacing those it had) */
    void setBreakpoints(String file, Map<Integer, BpSpec> specs) {
        synchronized (breakpoints) {
            Map<Integer, BpSpec> old = breakpoints.getOrDefault(file, Map.of());
            // a changed condition starts counting again
            for (Map.Entry<Integer, BpSpec> e : specs.entrySet())
                if (!e.getValue().equals(old.get(e.getKey()))) hitCounts.remove(file + ":" + e.getKey());
            breakpoints.put(file, new TreeMap<>(specs));
        }
        if (vm == null) return;
        worker.execute(() -> {
            try {
                EventRequestManager erm = vm.eventRequestManager();
                List<BreakpointRequest> old = new ArrayList<>();
                for (BreakpointRequest b : erm.breakpointRequests()) if (file.equals(b.getProperty("file"))) old.add(b);
                erm.deleteEventRequests(old);
                for (String cn : info.classes.keySet()) for (ReferenceType t : vm.classesByName(cn)) installBreakpoints(t, file);
            } catch (VMDisconnectedException ignored) {
                // ended
            }
        });
    }

    private void installBreakpoints(ReferenceType t) {
        List<String> files;
        synchronized (breakpoints) {
            files = new ArrayList<>(breakpoints.keySet());
        }
        for (String f : files) installBreakpoints(t, f);
    }

    private void installBreakpoints(ReferenceType t, String file) {
        Set<Integer> lines;
        synchronized (breakpoints) {
            lines = new TreeSet<>(breakpoints.getOrDefault(file, Map.of()).keySet());
        }
        for (int line : lines)
            for (BreakpointRequest b : requestsAt(t, file, line)) {
                b.putProperty("file", file);
                b.putProperty("line", line);
            }
    }

    /** breakpoint requests at every place line of file is in class t (enabled) */
    private List<BreakpointRequest> requestsAt(ReferenceType t, String file, int line) {
        List<BreakpointRequest> out = new ArrayList<>();
        DebugInfo.ClassInfo ci = info.classes.get(t.name());
        if (ci == null) return out;
        EventRequestManager erm = vm.eventRequestManager();
        Set<Long> seen = new HashSet<>();
        for (int codeLine : ci.codeLines(file, line)) {
            List<Location> locs;
            try {
                locs = t.locationsOfLine(codeLine);
            } catch (AbsentInformationException e) {
                continue;
            }
            // one stop per method: its first instruction of the line
            Map<Method, Location> first = new LinkedHashMap<>();
            for (Location l : locs) {
                Location f = first.get(l.method());
                if (f == null || l.codeIndex() < f.codeIndex()) first.put(l.method(), l);
            }
            for (Location l : first.values()) {
                if (!seen.add(l.method().hashCode() * 31L + l.codeIndex())) continue;
                BreakpointRequest b = erm.createBreakpointRequest(l);
                b.setSuspendPolicy(EventRequest.SUSPEND_ALL);
                b.enable();
                out.add(b);
            }
        }
        return out;
    }

    /** whether line of file has code a breakpoint can stop at (null: not known yet) */
    Boolean canStop(String file, int line) {
        for (DebugInfo.ClassInfo ci : info.classes.values()) if (!ci.codeLines(file, line).isEmpty()) return Boolean.TRUE;
        return null;
    }

    private void clearTemp() {
        if (tempRequests.isEmpty()) return;
        vm.eventRequestManager().deleteEventRequests(new ArrayList<>(tempRequests));
        tempRequests.clear();
        tempFile = null;
    }

    // ================================================================ running and stepping

    private void clearSteps(ThreadReference t) {
        EventRequestManager erm = vm.eventRequestManager();
        List<StepRequest> l = new ArrayList<>();
        for (StepRequest s : erm.stepRequests()) if (s.thread().equals(t)) l.add(s);
        erm.deleteEventRequests(l);
        erm.deleteEventRequests(new ArrayList<>(erm.methodEntryRequests()));
    }

    /** stopped in the run-time (at a condition being raised), not in the program */
    private static boolean inRuntime(ThreadReference t) {
        try {
            return t.frameCount() > 0 && t.frame(0).location().declaringType().name().startsWith("pli.runtime.");
        } catch (IncompatibleThreadStateException e) {
            return false;
        }
    }

    private void clearAllSteps() {
        EventRequestManager erm = vm.eventRequestManager();
        erm.deleteEventRequests(new ArrayList<>(erm.stepRequests()));
        erm.deleteEventRequests(new ArrayList<>(erm.methodEntryRequests()));
    }

    private void go() {
        pausedThread = null;
        ui(listener::resumed);
        vm.resume();
    }

    void resume() {
        worker.execute(() -> {
            try {
                if (pausedThread != null) go();
            } catch (VMDisconnectedException ignored) {
                // ended
            }
        });
    }

    void stepOver() { step(StepRequest.STEP_OVER); }

    void stepInto() { step(StepRequest.STEP_INTO); }

    void stepOut() { step(StepRequest.STEP_OUT); }

    private void step(int depth) {
        worker.execute(() -> {
            ThreadReference t = pausedThread;
            if (t == null) return;
            try {
                clearSteps(t);
                // stopped in the run-time (a condition being raised): step to where control goes next, such as its ON-unit
                int how = depth;
                Boolean toUnit;
                synchronized (raisedUnhandled) {
                    toUnit = raiseHandled.remove(t);
                    // stepping on from a condition no ON-unit handles: do stop when it ends the program
                    raisedUnhandled.remove(t);
                }
                if (Boolean.TRUE.equals(toUnit) && inRuntime(t)) {
                    // an ON-unit is about to run: stop where it starts (a step would pass by the run-time's
                    // dispatch method, which has no line numbers, and so miss it)
                    MethodEntryRequest me = vm.eventRequestManager().createMethodEntryRequest();
                    me.addThreadFilter(t);
                    for (String x : EXCLUDE) me.addClassExclusionFilter(x);
                    me.setSuspendPolicy(EventRequest.SUSPEND_ALL);
                    me.enable();
                    go();
                    return;
                }
                if (inRuntime(t)) how = StepRequest.STEP_INTO;
                StepRequest s = vm.eventRequestManager().createStepRequest(t, StepRequest.STEP_LINE, how);
                for (String x : EXCLUDE) s.addClassExclusionFilter(x);
                s.addCountFilter(1);
                s.setSuspendPolicy(EventRequest.SUSPEND_ALL);
                s.enable();
                go();
            } catch (VMDisconnectedException ignored) {
                // ended
            }
        });
    }

    /** run until line of file (or a breakpoint) */
    void runTo(String file, int line) {
        worker.execute(() -> {
            if (pausedThread == null) return;
            try {
                clearTemp();
                for (String cn : info.classes.keySet())
                    for (ReferenceType t : vm.classesByName(cn)) tempRequests.addAll(requestsAt(t, file, line));
                if (tempRequests.isEmpty()) {
                    ui(() -> listener.message("Line " + line + " has no statement to stop at", true));
                    return;
                }
                tempFile = file;
                tempLine = line;
                go();
            } catch (VMDisconnectedException ignored) {
                // ended
            }
        });
    }

    /** stop at the next statement the program runs */
    void pause() {
        worker.execute(() -> {
            if (vm == null || pausedThread != null) return;
            try {
                vm.suspend();
                EventRequestManager erm = vm.eventRequestManager();
                clearAllSteps();
                for (ThreadReference t : vm.allThreads()) {
                    String n = t.name();
                    if (!n.equals("main") && !n.startsWith("pli-task-")) continue;
                    StepRequest s = erm.createStepRequest(t, StepRequest.STEP_LINE, StepRequest.STEP_INTO);
                    for (String x : EXCLUDE) s.addClassExclusionFilter(x);
                    s.addCountFilter(1);
                    s.setSuspendPolicy(EventRequest.SUSPEND_ALL);
                    s.enable();
                }
                pauseRequested = true;
                ui(() -> listener.message("Pausing at the next statement (a program waiting for input pauses when it gets it)", false));
                vm.resume();
            } catch (VMDisconnectedException ignored) {
                // ended
            }
        });
    }

    // ================================================================ variables

    /** the variables frame f sees, worked out in the background; done gets them on the Swing thread */
    void variables(Frame f, Consumer<List<Var>> done) {
        worker.execute(() -> {
            List<Var> out;
            try {
                out = loadVariables(f);
            } catch (Exception e) {
                out = List.of(new Var("(cannot read the variables)", "", e.toString(), "?"));
            }
            List<Var> r = out;
            ui(() -> done.accept(r));
        });
    }

    /** the elements of an array, in the background */
    void elements(Var a, Consumer<List<Var>> done) {
        worker.execute(() -> {
            List<Var> out = new ArrayList<>();
            try {
                ThreadReference t = pausedThread;
                if (t == null) return;
                int n = Math.min(a.size, MAX_ELEMENTS);
                String all = invokeString(t, "elems", a.storage, vm.mirrorOf(0), vm.mirrorOf(n), str(a.format));
                String[] vals = all == null ? new String[0] : all.split("\u0001", -1);
                int[][] dims = parseShape(a.shape);
                for (int i = 0; i < n && i < vals.length; i++) {
                    String subs = subscripts(dims, i);
                    out.add(new Var(a.name + "(" + subs + ")", "", vals[i], a.key + "(" + subs + ")"));
                }
                if (a.size > n) out.add(new Var("…", "", (a.size - n) + " more elements not shown", a.key + "…"));
            } catch (Exception e) {
                out.add(new Var("(cannot read the elements)", "", e.toString(), a.key + "?"));
            }
            ui(() -> done.accept(out));
        });
    }

    private static int[][] parseShape(String shape) {
        String[] ds = shape.split(",");
        int[][] d = new int[ds.length][2];
        for (int k = 0; k < ds.length; k++) {
            String[] lh = ds[k].split(":");
            d[k][0] = Integer.parseInt(lh[0]);
            d[k][1] = Integer.parseInt(lh[1]);
        }
        return d;
    }

    /** subscripts of element i (row-major, as PL/I stores arrays) */
    private static String subscripts(int[][] dims, int i) {
        int[] s = new int[dims.length];
        for (int k = dims.length - 1; k >= 0; k--) {
            int ext = dims[k][1] - dims[k][0] + 1;
            s[k] = dims[k][0] + (ext > 0 ? i % ext : 0);
            i = ext > 0 ? i / ext : 0;
        }
        StringBuilder sb = new StringBuilder();
        for (int k = 0; k < s.length; k++) sb.append(k > 0 ? "," : "").append(s[k]);
        return sb.toString();
    }

    /** what a frame sees: its variables and their storage */
    private static final class Scope {
        ThreadReference t;
        DebugInfo.ClassInfo ci;
        List<DebugInfo.VarInfo> vis;
        final Map<String, ObjectReference> storage = new HashMap<>();
        final Set<String> present = new HashSet<>();
        /** when set: names resolve only to this method's variables (the one chosen in the variables view) */
        String only;
    }

    private Scope scope(Frame f) throws Exception {
        if (pausedThread == null) throw new IllegalStateException("the program is running");
        return scope(pausedThread, f);
    }

    private Scope scope(ThreadReference t, Frame f) throws Exception {
        Scope sc = new Scope();
        sc.t = t;
        DebugInfo.ClassInfo ci = info.classes.get(f.className);
        sc.ci = ci;
        StackFrame sf = t.frame(f.index);
        ReferenceType rt = sf.location().declaringType();
        Map<String, ObjectReference> storage = sc.storage;
        Set<String> present = sc.present;
        try {
            for (LocalVariable lv : sf.visibleVariables()) {
                try {
                    Value v = sf.getValue(lv);
                    present.add(lv.name());
                    if (v instanceof ObjectReference) storage.put(lv.name(), (ObjectReference) v);
                } catch (RuntimeException e) {
                    // not set yet
                }
            }
        } catch (AbsentInformationException e) {
            // no LocalVariableTable: only the static variables
        }
        List<DebugInfo.VarInfo> vis = ci.visible(f.method);
        for (DebugInfo.VarInfo vi : vis) {
            if (!vi.field) continue;
            Field fld = rt.fieldByName(vi.javaName);
            if (fld == null || !fld.isStatic()) continue;
            present.add(vi.javaName);
            Value v = rt.getValue(fld);
            if (v instanceof ObjectReference) storage.put(vi.javaName, (ObjectReference) v);
        }
        sc.vis = vis;
        return sc;
    }

    private List<Var> loadVariables(Frame f) throws Exception {
        List<Var> out = new ArrayList<>();
        if (pausedThread == null) return out;
        Scope sc = scope(f);
        ThreadReference t = sc.t;
        DebugInfo.ClassInfo ci = sc.ci;
        List<DebugInfo.VarInfo> vis = sc.vis;
        Map<String, ObjectReference> storage = sc.storage;
        Set<String> present = sc.present;
        // structures become nodes holding their members; an enclosing procedure's variables go under its name
        Map<String, Var> groups = new LinkedHashMap<>();
        Map<String, Var> outer = new LinkedHashMap<>();
        Set<String> names = new HashSet<>();
        List<Var> mine = out;
        for (DebugInfo.VarInfo vi : vis) {
            if (vi.method.equals(f.method)) {
                out = mine;
            } else {
                Var g = outer.get(vi.method);
                if (g == null) {
                    DebugInfo.ProcInfo pi = ci.procs.get(vi.method);
                    g = new Var(pi != null ? pi.name : vi.method, pi != null && pi.onUnit ? "enclosing ON-unit" : "enclosing procedure",
                            "", "@" + vi.method);
                    outer.put(vi.method, g);
                }
                out = g.children;
            }
            if (!vi.based && !present.contains(vi.javaName)) continue;
            String[] parts = vi.qual.split("\\.");
            // an inner procedure's variable hides an outer one of the same name
            if (parts.length == 1 && !names.add(vi.qual)) continue;
            Var v;
            if (vi.based) {
                v = new Var(parts[parts.length - 1], vi.type, "(BASED" + (vi.basedOn != null ? " on " + vi.basedOn : "")
                        + ": see the pointer)", vi.method + ":" + vi.qual);
            } else {
                ObjectReference s = storage.get(vi.javaName);
                v = new Var(parts[parts.length - 1], vi.type, s == null ? "(not allocated yet)" : invokeString(t, "show", s, str(vi.format)),
                        vi.method + ":" + vi.qual);
                if (s != null && vi.array || s != null && vi.controlled) {
                    String shape = invokeString(t, "shape", s);
                    if (shape != null) {
                        v.storage = s;
                        v.format = vi.format;
                        v.shape = shape;
                        v.size = ((IntegerValue) invoke(t, "size", s)).value();
                    }
                }
            }
            if (parts.length == 1) {
                out.add(v);
                continue;
            }
            // members: S.A.X goes under S and S.A
            Var parent = null;
            StringBuilder prefix = new StringBuilder();
            for (int k = 0; k < parts.length - 1; k++) {
                if (k > 0) prefix.append('.');
                prefix.append(parts[k]);
                String key = vi.method + "|" + prefix;
                Var g = groups.get(key);
                if (g == null) {
                    if (k == 0 && !names.add(parts[0])) break;
                    g = new Var(parts[k], k == 0 ? "structure" : "substructure", "", vi.method + ":" + prefix);
                    groups.put(key, g);
                    if (parent == null) out.add(g);
                    else parent.children.add(g);
                }
                parent = g;
            }
            if (parent != null) parent.children.add(v);
        }
        for (Var g : outer.values()) if (!g.children.isEmpty()) mine.add(g);
        return mine;
    }

    // ================================================================ watch expressions

    /** evaluate watch expressions in frame f, in the background; done gets one result per expression */
    void evaluate(Frame f, List<String> exprs, Consumer<List<WatchEval.Result>> done) {
        worker.execute(() -> {
            List<WatchEval.Result> out = new ArrayList<>();
            try {
                Scope sc = scope(f);
                WatchEval ev = new WatchEval(env(sc));
                for (String e : exprs) out.add(e.isBlank() ? new WatchEval.Result("", "", false) : ev.evaluate(e));
            } catch (Exception e) {
                out.clear();
                for (int i = 0; i < exprs.size(); i++) out.add(new WatchEval.Result("cannot read the program: " + e, "", true));
            }
            ui(() -> done.accept(out));
        });
    }

    /**
     * target = value, in frame f: target is a variable or element (method, if not null, is the
     * procedure whose variable it is); value is an expression. done gets null, or why it failed.
     */
    void assign(Frame f, String target, String method, String value, Consumer<String> done) {
        worker.execute(() -> {
            String err;
            try {
                Scope sc = scope(f);
                WatchEval ev = new WatchEval(env(sc));
                String raw = ev.rawValue(value);
                sc.only = method;
                WatchEval.Target t = ev.target(target);
                sc.only = null;
                Object[] h = (Object[]) t.ref.handle;
                DebugInfo.VarInfo vi = (DebugInfo.VarInfo) h[0];
                if (vi.setType == null) throw new WatchEval.Failure(vi.qual + " (" + vi.type + ") cannot be set from the debugger");
                int index = t.subs == null ? -1 : flatIndex(t.ref, t.subs);
                Value r = invoke(sc.t, "set", (ObjectReference) h[1], vm.mirrorOf(index), str(vi.setType), str(raw));
                err = r instanceof StringReference ? ((StringReference) r).value() : null;
            } catch (WatchEval.Failure e) {
                err = e.getMessage();
            } catch (Exception e) {
                err = "cannot set it: " + e;
            }
            String m = err;
            ui(() -> done.accept(m));
        });
    }

    private WatchEval.Env env(Scope sc) {
        return new WatchEval.Env() {
            public WatchEval.Ref resolve(List<String> names) { return resolveName(sc, names); }

            public String raw(WatchEval.Ref r, long[] subs) {
                Object[] h = (Object[]) r.handle;
                DebugInfo.VarInfo vi = (DebugInfo.VarInfo) h[0];
                ObjectReference st = (ObjectReference) h[1];
                try {
                    if (subs == null) return invokeString(sc.t, "raw", st, str(vi.format));
                    return invokeString(sc.t, "rawElem", st, vm.mirrorOf(flatIndex(r, subs)), str(vi.format));
                } catch (WatchEval.Failure e) {
                    throw e;
                } catch (Exception e) {
                    throw new WatchEval.Failure("cannot read " + r.qual + ": " + e);
                }
            }

            public List<String> rawAll(WatchEval.Ref r) {
                Object[] h = (Object[]) r.handle;
                DebugInfo.VarInfo vi = (DebugInfo.VarInfo) h[0];
                try {
                    String all = invokeString(sc.t, "rawAll", (ObjectReference) h[1], vm.mirrorOf(100_000), str(vi.format));
                    return all == null || all.isEmpty() ? List.of() : Arrays.asList(all.split("\u0001", -1));
                } catch (Exception e) {
                    throw new WatchEval.Failure("cannot read " + r.qual + ": " + e);
                }
            }

            public String show(WatchEval.Ref r) {
                try {
                    if (r.structure) {
                        StringBuilder sb = new StringBuilder();
                        for (String m : r.members) {
                            WatchEval.Ref leaf = resolveName(sc, Arrays.asList(m.split("\\.")));
                            if (sb.length() > 0) sb.append(";  ");
                            sb.append(m.substring(r.qual.length() + 1)).append(" = ").append(show(leaf));
                        }
                        return sb.toString();
                    }
                    Object[] h = (Object[]) r.handle;
                    return invokeString(sc.t, "show", (ObjectReference) h[1], str(((DebugInfo.VarInfo) h[0]).format));
                } catch (WatchEval.Failure e) {
                    throw e;
                } catch (Exception e) {
                    throw new WatchEval.Failure("cannot read " + r.qual + ": " + e);
                }
            }
        };
    }

    /** element subs of array r: its index in storage order (row-major) */
    private static int flatIndex(WatchEval.Ref r, long[] subs) {
        String[] dims = r.shape.split(",");
        if (subs.length != dims.length)
            throw new WatchEval.Failure(r.qual + " has " + dims.length + " dimension" + (dims.length == 1 ? "" : "s") + ", not " + subs.length);
        long flat = 0;
        for (int k = 0; k < dims.length; k++) {
            String[] lh = dims[k].split(":");
            long lo = Long.parseLong(lh[0]), hi = Long.parseLong(lh[1]);
            if (subs[k] < lo || subs[k] > hi)
                throw new WatchEval.Failure("SUBSCRIPTRANGE: subscript " + (k + 1) + " of " + r.qual + " is " + subs[k] + ", outside " + lo + ":" + hi);
            flat = flat * (hi - lo + 1) + (subs[k] - lo);
        }
        return (int) flat;
    }

    /**
     * the variable a (possibly partly) qualified name designates in scope: X finds PT.X if no other
     * X is visible; the innermost procedure's variables come first
     */
    private WatchEval.Ref resolveName(Scope sc, List<String> names) {
        List<String> g = new ArrayList<>();
        for (String n : names) g.add(n.toUpperCase(Locale.ROOT));
        String last = g.get(g.size() - 1);
        List<DebugInfo.VarInfo> leaves = new ArrayList<>();
        Map<String, String> structs = new LinkedHashMap<>(); // qual -> method
        String bestMethod = null;
        for (DebugInfo.VarInfo vi : sc.vis) {
            if (!vi.based && !sc.present.contains(vi.javaName)) continue;
            if (sc.only != null && !vi.method.equals(sc.only)) continue;
            List<String> p = Arrays.asList(vi.qual.toUpperCase(Locale.ROOT).split("\\."));
            if (p.get(p.size() - 1).equals(last) && subsequence(g, p)) {
                if (bestMethod == null) bestMethod = vi.method;
                if (vi.method.equals(bestMethod)) leaves.add(vi);
            }
            for (int k = 0; k < p.size() - 1; k++)
                if (p.get(k).equals(last) && subsequence(g, p.subList(0, k + 1))) structs.putIfAbsent(vi.qual.substring(0, prefixLen(vi.qual, k)), vi.method);
        }
        if (leaves.size() > 1) {
            // an exact (fully qualified) name wins
            for (DebugInfo.VarInfo vi : leaves) if (vi.qual.equalsIgnoreCase(String.join(".", g))) leaves = List.of(vi);
        }
        if (leaves.size() > 1) {
            List<String> qs = new ArrayList<>();
            for (DebugInfo.VarInfo vi : leaves) qs.add(vi.qual);
            throw new WatchEval.Failure(String.join(".", names) + " is ambiguous: " + String.join(", ", qs));
        }
        if (leaves.size() == 1) {
            DebugInfo.VarInfo vi = leaves.get(0);
            if (vi.based) throw new WatchEval.Failure(vi.qual + " is BASED: watch its pointer" + (vi.basedOn != null ? " " + vi.basedOn : ""));
            ObjectReference st = sc.storage.get(vi.javaName);
            if (st == null) throw new WatchEval.Failure(vi.qual + " is not allocated yet");
            WatchEval.Ref r = new WatchEval.Ref();
            r.qual = vi.qual;
            r.type = vi.type;
            r.handle = new Object[] {vi, st};
            try {
                r.shape = invokeString(sc.t, "shape", st);
            } catch (Exception e) {
                r.shape = null;
            }
            r.array = r.shape != null;
            return r;
        }
        if (structs.size() == 1) {
            String q = structs.keySet().iterator().next();
            WatchEval.Ref r = new WatchEval.Ref();
            r.qual = q;
            r.type = "structure";
            r.structure = true;
            r.members = new ArrayList<>();
            for (DebugInfo.VarInfo vi : sc.vis)
                if (vi.qual.startsWith(q + ".") && !vi.based && sc.present.contains(vi.javaName) && !r.members.contains(vi.qual)) r.members.add(vi.qual);
            return r;
        }
        if (structs.size() > 1) throw new WatchEval.Failure(String.join(".", names) + " is ambiguous: " + String.join(", ", structs.keySet()));
        throw new WatchEval.Failure(String.join(".", names) + " is not a variable here");
    }

    /** the length of the first k+1 parts of a qualified name */
    private static int prefixLen(String qual, int k) {
        int n = -1;
        for (int i = 0; i <= k; i++) n = qual.indexOf('.', n + 1);
        return n < 0 ? qual.length() : n;
    }

    /** g appears in p in order (PL/I partial qualification), and starts no later than p's level-1 name allows */
    private static boolean subsequence(List<String> g, List<String> p) {
        int i = 0;
        for (String x : p) if (i < g.size() && x.equals(g.get(i))) i++;
        return i == g.size();
    }

    private StringReference str(String s) {
        StringReference r = vm.mirrorOf(s);
        try {
            r.disableCollection();
        } catch (RuntimeException ignored) {
            // collected already: invoke will fail and be reported
        }
        return r;
    }

    private ClassType dbgClass;

    private Value invoke(ThreadReference t, String name, Value... args) throws Exception {
        if (dbgClass == null) {
            List<ReferenceType> l = vm.classesByName("pli.runtime.Dbg");
            if (l.isEmpty()) throw new IllegalStateException("the program's debugging support (pli.runtime.Dbg) is not loaded");
            dbgClass = (ClassType) l.get(0);
        }
        Method m = null;
        for (Method x : dbgClass.methodsByName(name)) if (x.argumentTypeNames().size() == args.length) m = x;
        if (m == null) throw new IllegalStateException("no Dbg." + name);
        return dbgClass.invokeMethod(t, m, Arrays.asList(args), ClassType.INVOKE_SINGLE_THREADED);
    }

    private String invokeString(ThreadReference t, String name, Value... args) throws Exception {
        Value v = invoke(t, name, args);
        return v instanceof StringReference ? ((StringReference) v).value() : null;
    }
}
