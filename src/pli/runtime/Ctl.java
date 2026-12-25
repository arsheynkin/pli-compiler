package pli.runtime;

import java.util.ArrayList;

/** A CONTROLLED variable: a stack of generations (each a cell or a PArr). */
public final class Ctl {
    private final String name;
    private final ArrayList<Object> gens = new ArrayList<>();

    Ctl(String name) { this.name = name; }

    /** The current (most recently allocated) generation. */
    public synchronized Object top() {
        if (gens.isEmpty()) throw RT.signal("ERROR", "CONTROLLED variable " + name + " is used but not allocated");
        return gens.get(gens.size() - 1);
    }

    public synchronized void push(Object gen) { gens.add(gen); }

    public synchronized void pop() {
        if (gens.isEmpty()) throw RT.signal("ERROR", "FREE " + name + ": the variable is not allocated");
        gens.remove(gens.size() - 1);
    }

    /** ALLOCATION built-in: the number of generations. */
    public synchronized long count() { return gens.size(); }

    /** for the debugger (which may stop the program anywhere): the generations, without locking */
    Object[] peek() {
        try {
            return gens.toArray();
        } catch (RuntimeException e) {
            return new Object[0];
        }
    }
}
