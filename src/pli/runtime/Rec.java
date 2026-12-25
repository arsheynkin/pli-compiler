package pli.runtime;

/**
 * One allocation of a BASED variable. A POINTER value refers to a Rec (or, after ADDR, directly
 * to a variable's storage). Member i holds the storage (a cell or a PArr) of the i-th elementary
 * item of the based structure; a based scalar or array has exactly one member.
 */
public final class Rec {
    public final Object[] m;
    final String name;
    boolean freed;
    /** made by ADDR of a structure that is not BASED (or for a structure argument): its members are the structure's storage */
    boolean view;
    Area area;
    long bytes;
    /** the byte layout of the members (as record I/O lays them out), or null if not known */
    String layout;

    Rec(int n, String name) {
        this.m = new Object[n];
        this.name = name;
    }
}
