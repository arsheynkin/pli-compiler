package pli.compiler;

import pli.compiler.Type.Kind;

import java.lang.reflect.Constructor;
import java.lang.reflect.Executable;
import java.lang.reflect.Field;
import java.lang.reflect.Member;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.net.MalformedURLException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Calls of Java methods: DCL F ENTRY(...) RETURNS(...) OPTIONS(JAVA) EXTERNAL('pkg.Class.method').
 * The class is found on the class path (the JDK, plus the -cp entries); the public method whose
 * parameters suit the arguments best is chosen when the program is compiled. An instance method takes
 * the object it is called on as its first argument (a HANDLE JAVA); EXTERNAL('pkg.Class.new') is a
 * constructor; a name with no method is a public static field, read by a call with no arguments.
 */
final class JavaLink {
    private JavaLink() {}

    /** the -cp entries: directories and jars holding the Java classes a program calls */
    static final List<Path> classPath = new ArrayList<>();

    private static ClassLoader loader;
    private static List<Path> loaderPath;

    /**
     * Start a compilation with this class path: a fresh loader, so classes rebuilt since the last
     * compilation (in the IDE, which compiles many times) are seen as they are now.
     */
    static synchronized void reset(List<Path> path) {
        if (loader instanceof URLClassLoader) {
            try {
                ((URLClassLoader) loader).close();
            } catch (java.io.IOException e) {
                // only releases jar files
            }
        }
        loader = null;
        classPath.clear();
        for (Path p : path) classPath.add(p.toAbsolutePath().normalize());
    }

    /** a loader for the JDK and the -cp entries (parent: the loader that loaded the compiler) */
    static synchronized ClassLoader loader() {
        if (loader == null || !classPath.equals(loaderPath)) {
            loaderPath = new ArrayList<>(classPath);
            loader = classPath.isEmpty() ? JavaLink.class.getClassLoader()
                    : new URLClassLoader(urls(classPath), JavaLink.class.getClassLoader());
        }
        return loader;
    }

    static URL[] urls(List<Path> paths) {
        URL[] u = new URL[paths.size()];
        for (int i = 0; i < u.length; i++) {
            try {
                u[i] = paths.get(i).toAbsolutePath().toUri().toURL();
            } catch (MalformedURLException e) {
                throw new IllegalArgumentException("bad class path entry " + paths.get(i));
            }
        }
        return u;
    }

    /** 'java.lang.Math.sqrt' -> {"java.lang.Math", "sqrt"} */
    static String[] split(String target, String entry, int line) {
        int dot = target.lastIndexOf('.');
        if (dot <= 0 || dot == target.length() - 1)
            throw new CompileError(line, "OPTIONS(JAVA) entry " + entry + " needs EXTERNAL('package.Class.method'), e.g."
                    + " EXTERNAL('java.lang.Math.sqrt')");
        return new String[] {target.substring(0, dot).trim(), target.substring(dot + 1).trim()};
    }

    static Class<?> findClass(String name, String entry, int line) {
        Class<?> c = tryClass(name);
        if (c != null) return c;
        throw new CompileError(line, entry + ": the Java class " + name + " is not found" + notFoundHint());
    }

    private static String notFoundHint() {
        return classPath.isEmpty() ? " (put the jar or folder that holds it on the Java class path: plic -cp, or Dependencies in the IDE)"
                : " on the class path " + classPath;
    }

    /** the class of this name (pkg.Outer.Inner is pkg.Outer$Inner), or null */
    private static Class<?> tryClass(String name) {
        String n = name;
        while (true) {
            try {
                return Class.forName(n, false, loader());
            } catch (ClassNotFoundException | LinkageError e) {
                int d = n.lastIndexOf('.');
                if (d <= 0) return null;
                n = n.substring(0, d) + "$" + n.substring(d + 1);
            }
        }
    }

    // ------------------------------------------------------------------ HANDLE JAVA('class')

    /** HANDLE JAVA('name'): the class's binary name (a class of java.lang may be named without its package) */
    static String handleClass(String written, int line) {
        Class<?> c = tryClass(written);
        if (c == null && !written.contains(".")) c = tryClass("java.lang." + written);
        if (c == null) throw new CompileError(line, "HANDLE JAVA('" + written + "'): the Java class " + written + " is not found" + notFoundHint());
        if (c.isPrimitive() || c.isArray())
            throw new CompileError(line, "HANDLE JAVA('" + written + "') must name a class or an interface");
        if (!Modifier.isPublic(c.getModifiers()))
            throw new CompileError(line, "HANDLE JAVA('" + written + "'): the Java class " + c.getName() + " is not public");
        return c.getName();
    }

    /** the class of a HANDLE JAVA type (found when it was declared) */
    static Class<?> cls(String binaryName) {
        try {
            return Class.forName(binaryName, false, loader());
        } catch (ClassNotFoundException | LinkageError e) {
            throw new IllegalStateException("internal: the Java class " + binaryName + " is no longer found");
        }
    }

    /** every object of class from is a to: assigning needs no check */
    static boolean fits(String to, String from) {
        return cls(to).isAssignableFrom(cls(from));
    }

    /** an object of class from may be a to: assigning it is checked when the program runs */
    static boolean mayHold(String to, String from) {
        Class<?> t = cls(to), f = cls(from);
        if (t.isAssignableFrom(f) || f.isAssignableFrom(t)) return true;
        if (t.isInterface() && f.isInterface()) return true;
        if (t.isInterface()) return !Modifier.isFinal(f.getModifiers());
        if (f.isInterface()) return !Modifier.isFinal(t.getModifiers());
        return false;
    }

    /**
     * A PL/I value assigned to a HANDLE JAVA(cls): the object it becomes. S: a CHARACTER value, as a String;
     * L: FIXED as a Long; I: as an Integer; B: FIXED DECIMAL as a BigDecimal; D: FLOAT as a Double; Z: a bit
     * as a Boolean. null: it cannot be.
     */
    static String dataToObject(Type from, String clsName) {
        Class<?> c = cls(clsName);
        switch (from.kind) {
            case CHAR: return from.numericPic() ? null : c.isAssignableFrom(String.class) ? "S" : null;
            case BIN:
                if (from.numericPic()) return null;
                if (c == Integer.class) return "I";
                if (c.isAssignableFrom(Long.class)) return "L";
                return c.isAssignableFrom(BigDecimal.class) ? "B" : null;
            case DEC: return c.isAssignableFrom(BigDecimal.class) ? "B" : null;
            case FLT: return c.isAssignableFrom(Double.class) ? "D" : null;
            case BOOL: return c.isAssignableFrom(Boolean.class) ? "Z" : null;
            case BIT: return from.len == 1 && !from.varying && c.isAssignableFrom(Boolean.class) ? "Z" : null;
            default: return null;
        }
    }

    /** a HANDLE JAVA(cls) assigned to PL/I data: CHARACTER takes its toString(); numbers and bits, a Number or Boolean */
    static boolean objectToData(String clsName, Type to) {
        Class<?> c = cls(clsName);
        switch (to.kind) {
            case CHAR: return true;
            case BIN: case DEC: case FLT:
                return Number.class.isAssignableFrom(c) || c.isAssignableFrom(Number.class) || c == Boolean.class && to.kind == Kind.BIN;
            case BIT: case BOOL:
                return c == Boolean.class || c.isAssignableFrom(Boolean.class);
            default: return false;
        }
    }

    /** what a PL/I argument is, for choosing among the Java methods */
    static final class ArgShape {
        final Type type;
        final boolean array;
        /** an ENTRY argument: the procedure (its parameters and RETURNS), given to Java as a callback */
        final Symbols.Proc entry;

        ArgShape(Type type, boolean array) {
            this(type, array, null);
        }

        ArgShape(Type type, boolean array, Symbols.Proc entry) {
            this.type = type;
            this.array = array;
            this.entry = entry;
        }
    }

    // ------------------------------------------------------------------ callbacks

    /**
     * The method of interface c that a PL/I procedure given for it stands for: c's abstract methods must
     * all take the same parameters and return the same type (one method, as Runnable or Comparator; or
     * several, as WindowListener, which all call the procedure). Throws IllegalArgumentException (why not).
     */
    static Method callbackMethod(Class<?> c) {
        if (!c.isInterface()) throw new IllegalArgumentException(c.getName() + " is not an interface");
        if (!Modifier.isPublic(c.getModifiers())) throw new IllegalArgumentException(c.getName() + " is not public");
        Method first = null;
        for (Method m : c.getMethods()) {
            if (!Modifier.isAbstract(m.getModifiers()) || isObjectMethod(m)) continue;
            if (first == null) first = m;
            else if (!java.util.Arrays.equals(first.getParameterTypes(), m.getParameterTypes()) || first.getReturnType() != m.getReturnType())
                throw new IllegalArgumentException(c.getName() + " has methods that take different parameters ("
                        + first.getName() + " and " + m.getName() + ")");
        }
        if (first == null) throw new IllegalArgumentException(c.getName() + " has no abstract method");
        return first;
    }

    /** equals, hashCode or toString, which every interface's objects have from Object */
    private static boolean isObjectMethod(Method m) {
        try {
            Object.class.getMethod(m.getName(), m.getParameterTypes());
            return true;
        } catch (NoSuchMethodException e) {
            return false;
        }
    }

    /** why procedure p cannot be a c (null: it can) */
    static String callbackProblem(Class<?> c, Symbols.Proc p) {
        Method m;
        try {
            m = callbackMethod(c);
        } catch (IllegalArgumentException e) {
            return e.getMessage();
        }
        String sam = c.getSimpleName() + "." + m.getName();
        Class<?>[] ps = m.getParameterTypes();
        if (p.params.size() != ps.length)
            return p.name + " has " + Resolver.n(p.params.size(), "parameter") + ", but " + sam + " passes " + ps.length;
        for (int i = 0; i < ps.length; i++) {
            Symbols.Var v = p.params.get(i);
            if (v.isArray() || v.structLeaves != null || v.structOf != null || v.controlled || v.structure)
                return "parameter " + v.name + " of " + p.name + " must be a scalar for " + sam;
            String why = javaToPli(ps[i], v.type);
            if (why != null) return "parameter " + v.name + " of " + p.name + " (" + v.type + ") cannot take the "
                    + ps[i].getSimpleName() + " that " + sam + " passes" + (why.isEmpty() ? "" : ": " + why);
        }
        Class<?> r = m.getReturnType();
        if (r == void.class) return null;
        if (p.ret.kind == Kind.VOID) return p.name + " needs RETURNS(...): " + sam + " returns " + r.getSimpleName();
        if (!pliToJava(p.ret, r)) return p.name + " returns " + p.ret + ", but " + sam + " returns " + r.getSimpleName();
        return null;
    }

    private static boolean isNumberClass(Class<?> c) {
        return c == long.class || c == int.class || c == short.class || c == byte.class || c == double.class || c == float.class
                || c == Long.class || c == Integer.class || c == Short.class || c == Byte.class || c == Double.class
                || c == Float.class || c == BigDecimal.class || c == BigInteger.class;
    }

    /** a Java argument of class c for a PL/I parameter of type t: null if it can be, else why not ("" for no reason to add) */
    private static String javaToPli(Class<?> c, Type t) {
        if (t.pic != null || t.kind == Kind.CHAR && t.wide()) return "a PICTURE or WIDECHAR parameter is not supported";
        switch (t.kind) {
            case BIN: case DEC: case FLT:
                return isNumberClass(c) || c == char.class || c == Character.class ? null : "";
            case CHAR:
                return null; // anything, by its toString()
            case BIT:
                return c == boolean.class || c == Boolean.class ? null : "";
            case JOBJ:
                if (c.isPrimitive()) return "declare it as a number or BIT";
                return mayHold(t.javaClass(), c.getName()) ? null : "";
            case PTR:
                // a pointer the program gave Java, back (or null, NULL)
                return t.handleOf() == null && c == Object.class ? null : "";
            default:
                return "";
        }
    }

    /** a PL/I result of type t returned to Java as a c */
    private static boolean pliToJava(Type t, Class<?> c) {
        boolean num = t.kind == Kind.BIN || t.kind == Kind.DEC || t.kind == Kind.FLT;
        if (c == boolean.class || c == Boolean.class) return t.kind == Kind.BIT || t.kind == Kind.BOOL;
        if (isNumberClass(c)) return num;
        if (c == char.class || c == Character.class) return t.kind == Kind.CHAR;
        if (c == String.class || c == CharSequence.class) return t.kind == Kind.CHAR || t.kind == Kind.JOBJ && mayHold(c.getName(), t.javaClass());
        if (t.kind == Kind.JOBJ) return mayHold(c.getName(), t.javaClass());
        if (t.kind == Kind.PTR) return t.handleOf() == null && c == Object.class;
        if (t.kind == Kind.CHAR) return c.isAssignableFrom(String.class);
        if (t.kind == Kind.BIN) return c.isAssignableFrom(Long.class);
        if (t.kind == Kind.FLT) return c.isAssignableFrom(Double.class);
        if (t.kind == Kind.DEC) return c.isAssignableFrom(BigDecimal.class);
        return false;
    }

    /** how pli.runtime.Callback makes the procedure's arguments (see there) */
    static String callbackSig(Class<?> c, Symbols.Proc p) {
        Method m = callbackMethod(c);
        Class<?>[] ps = m.getParameterTypes();
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < p.params.size(); i++) {
            Type t = p.params.get(i).type;
            if (i > 0) sb.append(';');
            switch (t.kind) {
                case BIN: sb.append('L'); break;
                case FLT: sb.append('D'); break;
                case DEC: sb.append('B').append(Math.max(t.scale, 0)); break;
                case CHAR: sb.append(t.varying || t.len < 0 ? 'V' : 'C').append(t.len); break;
                case BIT: sb.append(t.varying || t.len < 0 ? 'U' : 'T').append(t.len); break;
                case PTR: sb.append('P'); break;
                default:
                    // an object: checked when the callback runs if Java's parameter type does not make it sure
                    sb.append('O');
                    if (!fits(t.javaClass(), ps[i].getName())) sb.append(t.javaClass());
            }
        }
        return sb.append('>').toString();
    }

    /**
     * What EXTERNAL('pkg.Class.name') calls with these arguments: the public method that fits them best
     * (an instance method takes the object as its first argument), a constructor (name "new"), or, when
     * no method has that name, a public field: a static one with no arguments, an instance one with the
     * object as the only argument.
     */
    static Member choose(Class<?> cls, String name, List<ArgShape> args, String entry, int line) {
        if (!Modifier.isPublic(cls.getModifiers()))
            throw new CompileError(line, entry + ": the Java class " + cls.getName() + " is not public");
        List<Executable> named = new ArrayList<>();
        boolean ctor = name.equals("new");
        if (ctor) {
            if (cls.isInterface() || Modifier.isAbstract(cls.getModifiers()))
                throw new CompileError(line, entry + ": " + cls.getName() + " is " + (cls.isInterface() ? "an interface" : "abstract")
                        + ", so it has no objects of its own to make");
            for (Constructor<?> k : cls.getConstructors()) named.add(k);
            if (named.isEmpty()) throw new CompileError(line, entry + ": the Java class " + cls.getName() + " has no public constructor");
        } else {
            for (Method m : cls.getMethods()) if (m.getName().equals(name)) named.add(m);
            if (cls.isInterface()) {
                // the methods of Object (toString, equals, ...) are methods of every interface's objects
                for (Method m : Object.class.getMethods())
                    if (m.getName().equals(name) && !Modifier.isStatic(m.getModifiers())) named.add(m);
            }
        }
        if (named.isEmpty()) {
            Field f = publicField(cls, name);
            if (f != null) {
                String fn = cls.getName() + "." + name;
                if (Modifier.isStatic(f.getModifiers())) {
                    if (!args.isEmpty())
                        throw new CompileError(line, entry + ": " + fn + " is a static field, not a method: use it with no arguments");
                } else {
                    if (args.size() != 1)
                        throw new CompileError(line, entry + ": " + fn + " is a field of each object: give the object, a HANDLE JAVA('"
                                + cls.getName() + "'), as the only argument");
                    if (receiverScore(cls, args.get(0)) < 0)
                        throw new CompileError(line, entry + ": the field " + fn + " needs the object it belongs to, a HANDLE JAVA('"
                                + cls.getName() + "'), not " + describe(args));
                }
                if (f.getType().isArray())
                    throw new CompileError(line, entry + ": the field " + fn + " is an array, which cannot be given to PL/I");
                return f;
            }
            throw new CompileError(line, entry + ": the Java class " + cls.getName() + " has no public method or field " + name);
        }
        Executable best = null;
        int bestScore = -1;
        boolean tie = false;
        for (Executable m : named) {
            Class<?>[] ps = m.getParameterTypes();
            boolean inst = m instanceof Method && !Modifier.isStatic(m.getModifiers());
            int first = inst ? 1 : 0;
            if (ps.length + first != args.size()) continue; // (a varargs method needs its array given whole)
            int score = 0;
            if (inst) score = receiverScore(cls, args.get(0));
            for (int i = 0; i < ps.length && score >= 0; i++) {
                int s = score(ps[i], args.get(first + i));
                score = s < 0 ? -1 : score + s;
            }
            if (score < 0) continue;
            if (score > bestScore) {
                best = m;
                bestScore = score;
                tie = false;
            } else if (score == bestScore && !sameSignature(best, m)) {
                tie = true;
            }
        }
        if (best == null) {
            StringBuilder sb = new StringBuilder();
            // in a fixed order: getMethods() gives them in an order that differs between JVMs
            List<String> sigs = new ArrayList<>();
            for (Executable m : named) sigs.add(signature(m));
            java.util.Collections.sort(sigs);
            for (String sg : sigs) sb.append("\n    ").append(sg);
            throw new CompileError(line, entry + ": no " + (ctor ? "constructor of " + cls.getName() : "method " + cls.getName() + "." + name)
                    + " can take " + describe(args) + "; there are:" + sb
                    + (!ctor && (args.isEmpty() || args.get(0).type.kind != Kind.JOBJ) && hasInstance(named)
                            ? "\n  (an instance method takes the object it is called on, a HANDLE JAVA, as its first argument)" : ""));
        }
        if (tie)
            throw new CompileError(line, entry + ": more than one " + (ctor ? "constructor of " + cls.getName() : "method " + cls.getName() + "." + name)
                    + " fits " + describe(args) + "; give ENTRY(...) parameter descriptors to choose one");
        if (best instanceof Method && Modifier.isStatic(best.getModifiers()) && best.getDeclaringClass().isInterface())
            throw new CompileError(line, entry + ": " + signature(best) + " is a static method of an interface, which cannot be"
                    + " called (call it from a static method of a class)");
        if (best instanceof Method && ((Method) best).getReturnType().isArray())
            throw new CompileError(line, entry + ": " + signature(best) + " returns an array, which cannot be returned to PL/I");
        return best;
    }

    private static boolean hasInstance(List<Executable> l) {
        for (Executable m : l) if (m instanceof Method && !Modifier.isStatic(m.getModifiers())) return true;
        return false;
    }

    /** a method of an interface seen twice (declared in it and in Object): one method */
    private static boolean sameSignature(Executable a, Executable b) {
        return a.getName().equals(b.getName()) && java.util.Arrays.equals(a.getParameterTypes(), b.getParameterTypes());
    }

    private static Field publicField(Class<?> cls, String name) {
        try {
            return cls.getField(name);
        } catch (NoSuchFieldException e) {
            return null;
        }
    }

    /** the object an instance method of cls is called on: a HANDLE JAVA whose class is (or may be) cls */
    private static int receiverScore(Class<?> cls, ArgShape a) {
        if (a.array || a.type.kind != Kind.JOBJ) return -1;
        Class<?> r = cls(a.type.javaClass());
        if (cls.isAssignableFrom(r)) return 20;
        return mayHold(cls.getName(), r.getName()) ? 10 : -1;
    }

    /**
     * How well a PL/I argument suits a Java parameter type (higher is better; -1: it cannot be passed).
     * Arrays: FIXED BINARY as long[], FLOAT as double[], FIXED DECIMAL as BigDecimal[], CHARACTER as
     * String[] (passed by reference: changes the method makes are seen by the program).
     */
    static int score(Class<?> c, ArgShape a) {
        Type t = a.type;
        Kind k = t.kind;
        if (a.entry != null) return callbackProblem(c, a.entry) == null ? 15 : -1;
        if (k == Kind.ENTRY) return -1;
        if (!a.array && k == Kind.JOBJ) {
            // an object: a parameter of its class scores best, one of a superclass or interface less
            if (c.isPrimitive()) return -1;
            Class<?> o = cls(t.javaClass());
            if (c == o) return 20;
            return c.isAssignableFrom(o) ? 20 - Math.min(10, distance(o, c)) : -1;
        }
        if (!a.array && t.isNullPtr()) return c.isPrimitive() ? -1 : 1;
        // a POINTER: for a parameter of class Object, as it is (Java can keep it and give it back, not look into it)
        if (!a.array && k == Kind.PTR && t.handleOf() == null) return c == Object.class ? 10 : -1;
        boolean picNum = t.numericPic();
        if (a.array) {
            if (c == long[].class) return k == Kind.BIN && t.arrKind() == 0 && !picNum ? 20 : -1;
            if (c == double[].class) return k == Kind.FLT && t.arrKind() == 1 && !picNum ? 20 : -1;
            if (c == BigDecimal[].class) return k == Kind.DEC && t.arrKind() == 3 && t.binScale() == null && !picNum ? 20 : -1;
            if (c == String[].class) return k == Kind.CHAR && t.arrKind() == 2 && !t.wide() && t.pic == null ? 20 : -1;
            boolean chars = k == Kind.CHAR && t.arrKind() == 2 && !t.wide() && t.pic == null;
            if (c == CharSequence[].class) return chars ? 18 : -1;
            if (c == Object[].class || c == Comparable[].class) return chars ? 16 : -1;
            return -1;
        }
        // a primitive type scores twice its fit; its wrapper class one less (so int is chosen over Integer)
        Class<?> prim = c;
        boolean boxed = true;
        if (c == Long.class) prim = long.class;
        else if (c == Integer.class) prim = int.class;
        else if (c == Short.class) prim = short.class;
        else if (c == Byte.class) prim = byte.class;
        else if (c == Double.class) prim = double.class;
        else if (c == Float.class) prim = float.class;
        else if (c == Boolean.class) prim = boolean.class;
        else if (c == Character.class) prim = char.class;
        else boxed = false;
        int f = fit(prim, t);
        return f < 0 ? -1 : boxed ? 2 * f - 1 : 2 * f;
    }

    private static int fit(Class<?> c, Type t) {
        Kind k = t.kind == Kind.BOOL ? Kind.BIT : t.kind;
        boolean num = k == Kind.BIN || k == Kind.DEC || k == Kind.FLT;
        boolean whole = k == Kind.BIN || k == Kind.DEC && t.scale == 0 && t.binScale() == null;
        if (c == long.class) return k == Kind.BIN ? 10 : whole ? 8 : num ? 1 : -1;
        if (c == int.class) return k == Kind.BIN ? (t.prec <= 31 ? 9 : 7) : whole ? 7 : num ? 1 : -1;
        if (c == short.class) return k == Kind.BIN ? (t.prec <= 15 ? 8 : 4) : -1;
        if (c == byte.class) return k == Kind.BIN ? (t.prec <= 7 ? 8 : 3) : -1;
        if (c == double.class) return k == Kind.FLT ? 10 : k == Kind.DEC ? (whole ? 6 : 8) : k == Kind.BIN ? 6 : -1;
        if (c == float.class) return k == Kind.FLT ? (t.prec <= 6 ? 9 : 8) : num ? 3 : -1;
        if (c == BigDecimal.class) return k == Kind.DEC ? 10 : k == Kind.BIN ? 5 : k == Kind.FLT ? 3 : -1;
        if (c == BigInteger.class) return whole ? 7 : -1;
        if (c == boolean.class) return k == Kind.BIT ? 10 : -1;
        if (c == char.class) return k == Kind.CHAR && !t.varying && t.len == 1 ? 9 : -1;
        if (c == String.class) return k == Kind.CHAR ? 10 : -1;
        if (c == CharSequence.class) return k == Kind.CHAR ? 9 : -1;
        if (c == Object.class && k == Kind.CHAR) return 3;
        // other classes (Object, Number, Comparable, ...): a number or bit boxed, if the box is one
        if (!c.isPrimitive() && !t.numericPic()) {
            if (k == Kind.BIN && c.isAssignableFrom(Long.class)) return 2;
            if (k == Kind.DEC && c.isAssignableFrom(BigDecimal.class)) return 2;
            if (k == Kind.FLT && c.isAssignableFrom(Double.class)) return 2;
            if (k == Kind.BIT && t.len == 1 && c.isAssignableFrom(Boolean.class)) return 2;
        }
        return -1;
    }

    /** how many steps up from class o its superclass or interface c is */
    private static int distance(Class<?> o, Class<?> c) {
        if (c.isInterface()) return 5;
        int n = 0;
        for (Class<?> k = o; k != null && k != c; k = k.getSuperclass()) n++;
        return n;
    }

    static String describe(List<ArgShape> args) {
        if (args.isEmpty()) return "no arguments";
        StringBuilder sb = new StringBuilder("(");
        for (int i = 0; i < args.size(); i++) {
            if (i > 0) sb.append(", ");
            ArgShape a = args.get(i);
            if (a.entry != null) sb.append("procedure ").append(a.entry.name);
            else sb.append(a.type).append(a.array ? " array" : "");
        }
        return sb.append(")").toString();
    }

    static String signature(Member mem) {
        if (mem instanceof Field) {
            Field f = (Field) mem;
            return (Modifier.isStatic(f.getModifiers()) ? "static " : "") + (Modifier.isFinal(f.getModifiers()) ? "final " : "")
                    + f.getType().getSimpleName() + " " + f.getDeclaringClass().getName() + "." + f.getName();
        }
        Executable m = (Executable) mem;
        boolean ctor = m instanceof Constructor;
        StringBuilder sb = new StringBuilder();
        if (!ctor) sb.append(Modifier.isStatic(m.getModifiers()) ? "static " : "")
                .append(((Method) m).getReturnType().getSimpleName()).append(' ');
        sb.append(m.getDeclaringClass().getName()).append('.').append(ctor ? "new" : m.getName()).append('(');
        Class<?>[] ps = m.getParameterTypes();
        for (int i = 0; i < ps.length; i++) sb.append(i > 0 ? ", " : "").append(ps[i].getSimpleName());
        return sb.append(')').toString();
    }

    /** the class to name in the call: the one that declares the method (or field), if it is public */
    static String owner(Class<?> named, Member m) {
        Class<?> d = m.getDeclaringClass();
        return internalName(Modifier.isPublic(d.getModifiers()) ? d : named);
    }

    static String internalName(Class<?> c) {
        return c.getName().replace('.', '/');
    }

    static String desc(Class<?> c) {
        if (c == void.class) return "V";
        if (c == long.class) return "J";
        if (c == int.class) return "I";
        if (c == short.class) return "S";
        if (c == byte.class) return "B";
        if (c == char.class) return "C";
        if (c == boolean.class) return "Z";
        if (c == double.class) return "D";
        if (c == float.class) return "F";
        if (c.isArray()) return "[" + desc(c.getComponentType());
        return "L" + internalName(c) + ";";
    }

    static String desc(Executable m) {
        StringBuilder sb = new StringBuilder("(");
        for (Class<?> p : m.getParameterTypes()) sb.append(desc(p));
        return sb.append(')').append(m instanceof Method ? desc(((Method) m).getReturnType()) : "V").toString();
    }

    /** the type of what the member gives: a method's result, the object a constructor makes, a field's value */
    static Class<?> valueClass(Member m) {
        if (m instanceof Method) return ((Method) m).getReturnType();
        if (m instanceof Field) return ((Field) m).getType();
        return m.getDeclaringClass();
    }

    /** an instance method: called on its first argument */
    static boolean isInstance(Member m) {
        return (m instanceof Method || m instanceof Field) && !Modifier.isStatic(m.getModifiers());
    }

    /** the PL/I type the Java result is converted from (before it becomes the RETURNS type) */
    static Type resultType(Class<?> r, Type ret) {
        // RETURNS(HANDLE JAVA(...)): any object result (a String, a Long, ...) is kept as the object it is
        if (ret.kind == Kind.JOBJ && !r.isPrimitive()) return Type.jobj(r.getName());
        // RETURNS(POINTER) of a method that returns Object: a pointer the program gave Java, given back
        if (ret.kind == Kind.PTR && ret.handleOf() == null && r == Object.class) return ret;
        return resultType(r);
    }

    static Type resultType(Class<?> r) {
        if (r == long.class || r == int.class || r == short.class || r == byte.class
                || r == Long.class || r == Integer.class || r == Short.class || r == Byte.class) return Type.bin(63);
        if (r == double.class || r == float.class || r == Double.class || r == Float.class) return Type.FLT16;
        if (r == boolean.class || r == Boolean.class) return Type.BOOL;
        if (r == BigDecimal.class || r == BigInteger.class) return Type.DECDYN;
        if (r == char.class || r == Character.class || r == String.class) return Type.CHARVAR;
        return Type.jobj(r.getName()); // any other object: a HANDLE JAVA (assigned to CHARACTER: its toString())
    }
}
