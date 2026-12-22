package dev.todaka.summarloom.sql;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class TransactionTest {

    private final FakeDatabase database = new FakeDatabase();
    private final PooledDataSource dataSource = new PooledDataSource(database, PooledDataSource.Settings.DEFAULT);
    private final TransactionManager manager = new TransactionManager(dataSource);
    private final TransactionTemplate template = new TransactionTemplate(manager);
    private final JdbcTemplate jdbc = new JdbcTemplate(dataSource);

    @AfterEach
    void close() {
        assertNull(TransactionManager.current(dataSource));
        dataSource.close();
        assertEquals(0, database.open.get());
    }

    private TransactionTemplate with(Propagation propagation) {
        return new TransactionTemplate(manager,
                new TransactionDefinition(propagation, Isolation.SERIALIZABLE, true, null));
    }

    private void assertLog(String... entries) {
        assertEquals(List.of(entries), database.log);
    }

    @Test
    void commitsAndRollsBack() {
        assertEquals(1, template.<Integer, RuntimeException>execute(_ -> jdbc.update("a")));
        assertThrows(IOException.class, () -> template.execute(_ -> {
            throw new IOException();
        }));
        template.executeWithoutResult(TransactionStatus::setRollbackOnly);
        assertLog("1:begin DEFAULT", "1:a[]", "1:commit", "1:begin DEFAULT", "1:rollback", "1:begin DEFAULT",
                "1:rollback");
    }

    @Test
    void propagates() {
        template.executeWithoutResult(_ -> {
            with(Propagation.REQUIRED).executeWithoutResult(_ -> jdbc.update("joined"));
            with(Propagation.REQUIRES_NEW).executeWithoutResult(_ -> jdbc.update("new"));
            with(Propagation.NOT_SUPPORTED).executeWithoutResult(_ -> jdbc.update("without"));
            with(Propagation.MANDATORY).executeWithoutResult(_ -> jdbc.update("mandatory"));
            assertThrows(TransactionException.class, () -> with(Propagation.NEVER).executeWithoutResult(_ -> { }));
        });
        assertThrows(TransactionException.class, () -> with(Propagation.MANDATORY).executeWithoutResult(_ -> { }));
        with(Propagation.SUPPORTS).executeWithoutResult(_ -> jdbc.update("supports"));
        assertLog("1:begin DEFAULT", "1:joined[]", "2:begin SERIALIZABLE read only", "2:new[]", "2:commit",
                "2:without[]", "1:mandatory[]", "1:commit", "1:supports[]");
    }

    @Test
    void doesNotCommitAfterAFailureOfAnotherMethod() {
        assertThrows(UnexpectedRollbackException.class, () -> template.executeWithoutResult(_ ->
                assertThrows(IllegalStateException.class, () -> template.executeWithoutResult(_ -> {
                    throw new IllegalStateException();
                }))));
        assertLog("1:begin DEFAULT", "1:rollback");
    }

    @Test
    void reportsAnUnknownOutcome() {
        database.commitFailure = new DataAccessResourceFailureException("lost", null);
        assertThrows(UnknownTransactionOutcomeException.class, () -> template.executeWithoutResult(_ -> { }));
        database.commitFailure = new CannotAcquireLockException("deadlock", "40001", 1213);
        assertThrows(CannotAcquireLockException.class, () -> template.executeWithoutResult(_ -> { }));
    }

    @Test
    void limitsTheTime() {
        var limited = new TransactionTemplate(manager,
                new TransactionDefinition(Propagation.REQUIRED, Isolation.DEFAULT, false, Duration.ofMillis(20)));
        assertThrows(QueryTimeoutException.class, () -> limited.executeWithoutResult(_ -> {
            jdbc.update("in time");
            Thread.sleep(30);
            jdbc.update("too late");
        }));
        assertLog("1:begin DEFAULT", "1:in time[]", "1:rollback");
    }

    @Transactional(rollbackFor = IOException.class, noRollbackFor = IllegalStateException.class)
    static class Rules {}

    @Test
    void followsRollbackRules() {
        var rules = Rules.class.getAnnotation(Transactional.class);
        assertTrue(TransactionInterceptor.isRollback(rules, new java.io.FileNotFoundException()));
        assertFalse(TransactionInterceptor.isRollback(rules, new Exception()));
        assertFalse(TransactionInterceptor.isRollback(rules, new IllegalStateException()));
        assertTrue(TransactionInterceptor.isRollback(rules, new IllegalArgumentException()));
        assertTrue(TransactionInterceptor.isRollback(rules, new StackOverflowError()));
    }
}
