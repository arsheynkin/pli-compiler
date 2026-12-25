package pli.runtime;

/** Thrown to perform a non-local GO TO (out of a nested procedure or an ON-unit). */
public class GotoSignal extends RuntimeException {
    public final int id;

    public GotoSignal(int id) {
        super(null, null, false, false);
        this.id = id;
    }
}
