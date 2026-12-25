package pli.runtime;

/** A PL/I condition (ZERODIVIDE, SUBSCRIPTRANGE, CONVERSION, ...) raised at run time. */
public class PLIError extends RuntimeException {
    public final String condition;

    public PLIError(String condition, String message) {
        super(message);
        this.condition = condition;
    }
}
