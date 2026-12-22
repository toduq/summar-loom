package dev.todaka.summarloom.sql;

import java.time.Duration;

/**
 * The properties of a transaction. Those after the propagation apply only if a transaction is started.
 *
 * @param timeout the time limit for all statements together, or null
 */
public record TransactionDefinition(Propagation propagation, Isolation isolation, boolean readOnly, Duration timeout) {

    public static final TransactionDefinition DEFAULT =
            new TransactionDefinition(Propagation.REQUIRED, Isolation.DEFAULT, false, null);
}
