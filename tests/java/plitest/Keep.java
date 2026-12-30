package plitest;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/** for javaptr.pli: Java keeps PL/I pointers as objects, and gives them back */
public final class Keep {
    private static final Map<String, Object> byName = new HashMap<>();
    private static final List<Object> list = new ArrayList<>();

    private Keep() {}

    public static void put(String k, Object p) { byName.put(k, p); }

    public static Object get(String k) { return byName.get(k); }

    public static boolean isNull(Object p) { return p == null; }

    public static Object same(Object p) { return p; }

    public static void add(Object p) { list.add(p); }

    public static void each(Consumer<Object> f) { list.forEach(f); }

    public static Object notPointer() { return "a string"; }
}
