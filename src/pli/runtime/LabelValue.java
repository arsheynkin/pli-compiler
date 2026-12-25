package pli.runtime;

/** The value of a LABEL variable: a label constant (its number in the program, and its name). */
public final class LabelValue {
    final int id;
    final String name;

    LabelValue(int id, String name) {
        this.id = id;
        this.name = name;
    }

    @Override
    public String toString() { return name; }
}
