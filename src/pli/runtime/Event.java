package pli.runtime;

/** An EVENT variable: a completion value ('0'B / '1'B) and a status value. */
public final class Event {
    volatile boolean complete;
    volatile long status;
    /** associated with a task that is still running */
    volatile boolean active;
    /** associated with a record I/O statement (EVENT option) that has not been waited for */
    volatile boolean ioPending;
    /** the condition the I/O statement raised, to be raised by WAIT: its name, message (null: resumable) and RT.CondInfo */
    String ioCond, ioMsg;
    Object ioInfo;
}
