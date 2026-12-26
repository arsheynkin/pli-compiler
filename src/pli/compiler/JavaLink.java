package pli.compiler;

import pli.compiler.Type.Kind;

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
 * The class is found on the class path (the JDK, plus the -cp entries); the public static method
 * whose parameters suit the arguments best is chosen when the program is compiled.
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
        String n = name;
        while (true) {
            try {
                return Class.forName(n, false, loader());
            } catch (ClassNotFoundException | LinkageError e) {
                // pkg.Outer.Inner is the class pkg.Outer$Inner
                int d = n.lastIndexOf('.');
                if (d <= 0) break;
                n = n.substring(0, d) + "$" + n.substring(d + 1);
            }
        }
        throw new CompileError(line, entry + ": the Java class " + name + " is not found"
                + (classPath.isEmpty() ? " (put the jar or folder that holds it on the Java class path: plic -cp, or Dependencies in the IDE)" : " on the class path " + classPath));
    }

    /** what a PL/I argument is, for choosing among the Java methods */
    static final class ArgShape {
        final Type type;
        final boolean array;

        ArgShape(Type type, boolean array) {
            this.type = type;
            this.array = array;
        }
    }

    /** the public static method name of cls that fits the arguments best */
    static Method choose(Class<?> cls, String name, List<ArgShape> args, String entry, int line) {
        List<Method> named = new ArrayList<>();
        for (Method m : cls.getMethods()) if (m.getName().equals(name) && Modifier.isStatic(m.getModifiers())) named.add(m);
        if (named.isEmpty())
            throw new CompileError(line, entry + ": the Java class " + cls.getName() + " has no public static method " + name);
        Method best = null;
        int bestScore = -1;
        boolean tie = false;
        for (Method m : named) {
            Class<?>[] ps = m.getParameterTypes();
            if (ps.length != args.size()) continue; // (a varargs method needs its array given whole)
            int score = 0;
            for (int i = 0; i < ps.length && score >= 0; i++) {
                int s = score(ps[i], args.get(i));
                score = s < 0 ? -1 : score + s;
            }
            if (score < 0) continue;
            if (score > bestScore) {
                best = m;
                bestScore = score;
                tie = false;
            } else if (score == bestScore) {
                tie = true;
            }
        }
        if (best == null) {
            StringBuilder sb = new StringBuilder();
            for (Method m : named) sb.append("\n    ").append(signature(m));
            throw new CompileError(line, entry + ": no method " + cls.getName() + "." + name + " can take "
                    + describe(args) + "; there are:" + sb);
        }
        if (tie)
            throw new CompileError(line, entry + ": more than one method " + cls.getName() + "." + name + " fits "
                    + describe(args) + "; give ENTRY(...) parameter descriptors to choose one");
        if (best.getDeclaringClass().isInterface())
            throw new CompileError(line, entry + ": " + signature(best) + " is a static method of an interface, which cannot be"
                    + " called (call it from a static method of a class)");
        if (!Modifier.isPublic(cls.getModifiers()))
            throw new CompileError(line, entry + ": the Java class " + cls.getName() + " is not public");
        if (best.getReturnType().isArray())
            throw new CompileError(line, entry + ": " + signature(best) + " returns an array, which cannot be returned to PL/I");
        return best;
    }

    /**
     * How well a PL/I argument suits a Java parameter type (higher is better; -1: it cannot be passed).
     * Arrays: FIXED BINARY as long[], FLOAT as double[], FIXED DECIMAL as BigDecimal[], CHARACTER as
     * String[] (passed by reference: changes the method makes are seen by the program).
     */
    static int score(Class<?> c, ArgShape a) {
        Type t = a.type;
        Kind k = t.kind;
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
        if (c == Object.class) return k == Kind.CHAR ? 3 : -1;
        return -1;
    }

    static String describe(List<ArgShape> args) {
        if (args.isEmpty()) return "no arguments";
        StringBuilder sb = new StringBuilder("(");
        for (int i = 0; i < args.size(); i++) {
            if (i > 0) sb.append(", ");
            sb.append(args.get(i).type).append(args.get(i).array ? " array" : "");
        }
        return sb.append(")").toString();
    }

    static String signature(Method m) {
        StringBuilder sb = new StringBuilder(m.getReturnType().getSimpleName()).append(' ')
                .append(m.getDeclaringClass().getName()).append('.').append(m.getName()).append('(');
        Class<?>[] ps = m.getParameterTypes();
        for (int i = 0; i < ps.length; i++) sb.append(i > 0 ? ", " : "").append(ps[i].getSimpleName());
        return sb.append(')').toString();
    }

    /** the class to name in the call: the one that declares the method, if it is public */
    static String owner(Class<?> named, Method m) {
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

    static String desc(Method m) {
        StringBuilder sb = new StringBuilder("(");
        for (Class<?> p : m.getParameterTypes()) sb.append(desc(p));
        return sb.append(')').append(desc(m.getReturnType())).toString();
    }

    /** the PL/I type the Java result is converted from (before it becomes the RETURNS type) */
    static Type resultType(Class<?> r) {
        if (r == long.class || r == int.class || r == short.class || r == byte.class
                || r == Long.class || r == Integer.class || r == Short.class || r == Byte.class) return Type.bin(63);
        if (r == double.class || r == float.class || r == Double.class || r == Float.class) return Type.FLT16;
        if (r == boolean.class || r == Boolean.class) return Type.BOOL;
        if (r == BigDecimal.class || r == BigInteger.class) return Type.DECDYN;
        return Type.CHARVAR; // char, String and any other object (its toString())
    }
}
