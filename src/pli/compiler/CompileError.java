package pli.compiler;

/** A diagnostic that stops compilation. */
final class CompileError extends RuntimeException {
    int line;
    /** source file the error is in (set when several are compiled together); null: the main one */
    String file;

    CompileError(int line, String msg) {
        super(msg);
        this.line = line;
    }

    CompileError(String file, int line, String msg) {
        super(msg);
        this.line = line;
        this.file = file;
    }
}
