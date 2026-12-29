package plitest;

/** Stored procedures for tests/sql_derby.pli: Derby runs them (CREATE PROCEDURE ... EXTERNAL NAME). */
public class SqlProcs {
    /** IN amount, OUT amount with 10% added, INOUT a count that goes up by one */
    public static void addTax(int amount, int[] total, int[] count) {
        total[0] = amount + amount / 10;
        count[0]++;
    }

    /** OUT a name, NULL when id is 0 */
    public static void nameOf(int id, String[] name) {
        name[0] = id == 0 ? null : "item" + id;
    }
}
