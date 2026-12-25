package pli.runtime;

import java.util.Map;

/**
 * Condition prefixes. The compiler records, for each source line where the conditions in force
 * change, which conditions are disabled there (a table returned by the program class's $conds
 * method). A condition that is about to be raised is looked up for the statement that raised it
 * (the innermost frame of the program's code), so prefixes apply lexically, as PL/I requires, and
 * cost nothing until a condition occurs. SIZE and STRINGSIZE, which are disabled unless a prefix
 * enables them, are checked by code the compiler generates only where they are enabled.
 */
public final class Conds {
    private Conds() {}

    public static final int CONVERSION = 1, FIXEDOVERFLOW = 2, OVERFLOW = 4, UNDERFLOW = 8, ZERODIVIDE = 16, SIZE = 32,
            SUBSCRIPTRANGE = 64, STRINGRANGE = 128, STRINGSIZE = 256, INVALIDOP = 512;
    /** disabled when no prefix says otherwise */
    public static final int DEFAULT = SIZE | STRINGSIZE;
    /** NOSIZE was given (pictures check SIZE unless it is) */
    public static final int NOSIZE_GIVEN = 1 << 16;

    public static int bit(String cond) {
        switch (cond) {
            case "CONVERSION": return CONVERSION;
            case "FIXEDOVERFLOW": return FIXEDOVERFLOW;
            case "OVERFLOW": return OVERFLOW;
            case "UNDERFLOW": return UNDERFLOW;
            case "ZERODIVIDE": return ZERODIVIDE;
            case "SIZE": return SIZE;
            case "SUBSCRIPTRANGE": return SUBSCRIPTRANGE;
            case "STRINGRANGE": return STRINGRANGE;
            case "STRINGSIZE": return STRINGSIZE;
            case "INVALIDOP": return INVALIDOP;
            default: return 0;
        }
    }

    private static final Map<Class<?>, int[]> TABLES = new java.util.concurrent.ConcurrentHashMap<>();
    private static final StackWalker WALKER = StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE);

    /** pairs line, mask (sorted by line) from the class's $conds method */
    private static int[] load(Class<?> c) {
        try {
            String t = (String) c.getMethod("$conds").invoke(null);
            if (t.isEmpty()) return new int[0];
            String[] parts = t.split(";");
            int[] r = new int[parts.length * 2];
            for (int i = 0; i < parts.length; i++) {
                int k = parts[i].indexOf(':');
                r[2 * i] = Integer.parseInt(parts[i].substring(0, k));
                r[2 * i + 1] = Integer.parseInt(parts[i].substring(k + 1));
            }
            return r;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            return new int[0];
        }
    }

    /** the disabled-conditions mask at the statement of the program now running (0 if no prefix applies) */
    static int current() {
        StackWalker.StackFrame f = WALKER.walk(s -> s.filter(x -> RT.isProgramClass(x.getClassName()) && x.getLineNumber() > 0)
                .findFirst().orElse(null));
        if (f == null) return 0;
        int[] t = TABLES.computeIfAbsent(f.getDeclaringClass(), Conds::load);
        int line = f.getLineNumber(), m = 0;
        for (int i = 0; i < t.length && t[i] <= line; i += 2) m = t[i + 1];
        return m;
    }

    /** cond (one that is enabled by default) is disabled by a prefix of the statement now running */
    public static boolean disabled(String cond) {
        int b = bit(cond);
        return b != 0 && (current() & b) != 0;
    }

    /** SIZE of a picture: checked unless a NOSIZE prefix applies */
    static boolean noSize() { return (current() & NOSIZE_GIVEN) != 0; }
}
