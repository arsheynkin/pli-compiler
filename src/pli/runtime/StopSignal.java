package pli.runtime;

/** Thrown by STOP / EXIT to unwind to the program driver. */
public class StopSignal extends RuntimeException {
    public StopSignal() {
        super(null, null, false, false);
    }
}
