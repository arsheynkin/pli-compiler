package pli.runtime;

/** A TASK variable (also used for ATTACH ... THREAD). */
public final class Task {
    volatile Thread thread;
    volatile long priority;
    volatile String name = "";
    /** completes when the task ends; used by WAIT THREAD */
    final Event done = new Event();
}
