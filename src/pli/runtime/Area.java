package pli.runtime;

import java.util.LinkedHashSet;

/** An AREA variable: a bounded pool that BASED allocations can be made IN. */
public final class Area {
    final long size;
    long used;
    final LinkedHashSet<Rec> recs = new LinkedHashSet<>();
    /** true only for the value of the EMPTY() built-in */
    final boolean emptyValue;

    Area(long size, boolean emptyValue) {
        this.size = size;
        this.emptyValue = emptyValue;
    }

    synchronized void empty() {
        for (Rec r : recs) {
            r.freed = true;
            Ptrs.forget(r);
        }
        recs.clear();
        used = 0;
    }
}
