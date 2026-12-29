package pli.runtime;

/**
 * A pointer made by ADDR or by pointer arithmetic: element index of base, which is a variable's
 * storage (a cell or a PArr), a Rec, or a Rec whose members are the arrays of an array of
 * structures (then index is the structure element and count the number of elements).
 */
public final class Ptr {
    final Object base;

    /** the base of a pointer read from bytes that holds no address of this program's storage: it cannot be used */
    static final Object WILD = new Object();
    final long index;
    /** bytes in one element: what POINTERADD moves by */
    final int size;
    /** for an array of structures: the number of elements; else 0 */
    final int count;

    /** the byte layout of base (as record I/O lays it out), when known: a BASED variable of another shape can overlay it */
    final String layout;

    Ptr(Object base, long index, int size, int count) {
        this(base, index, size, count, null);
    }

    Ptr(Object base, long index, int size, int count, String layout) {
        this.base = base;
        this.index = index;
        this.size = Math.max(size, 1);
        this.count = count;
        this.layout = layout;
    }

    /** the byte offset in base that the pointer refers to */
    long offset() { return index * size; }
}
