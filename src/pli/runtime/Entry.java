package pli.runtime;

import java.lang.reflect.Method;

/** The value of an ENTRY variable: a procedure, with the storage it uses of its enclosing blocks. */
public final class Entry {
    final Class<?> cls;
    final String method;
    final Object[] captured;
    final String name;
    private Method m;

    Entry(Class<?> cls, String method, Object[] captured, String name) {
        this.cls = cls;
        this.method = method;
        this.captured = captured;
        this.name = name;
    }

    Method method() {
        if (m == null) {
            for (Method x : cls.getMethods()) if (x.getName().equals(method)) m = x;
            if (m == null) throw RT.signal("ERROR", "procedure " + name + " cannot be found");
        }
        return m;
    }

    @Override
    public String toString() { return name; }
}
