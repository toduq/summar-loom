package dev.todaka.summarloom.sql;

import dev.todaka.summarloom.context.Annotations;
import dev.todaka.summarloom.context.MethodInterceptor;
import dev.todaka.summarloom.context.ObjectProvider;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.time.Duration;
import java.util.List;

/** Implements {@link Transactional}. */
final class TransactionInterceptor implements MethodInterceptor {

    private final ObjectProvider<TransactionManager> manager;

    TransactionInterceptor(ObjectProvider<TransactionManager> manager) {
        this.manager = manager;
    }

    private static Transactional find(Class<?> beanType, Method method) {
        var annotation = Annotations.find(method, Transactional.class);
        if (annotation == null && Modifier.isPublic(method.getModifiers()) && !Modifier.isStatic(method.getModifiers())) {
            annotation = Annotations.find(beanType, Transactional.class);
            if (annotation == null) {
                annotation = Annotations.find(method.getDeclaringClass(), Transactional.class);
            }
        }
        return annotation;
    }

    @Override
    public boolean matches(Class<?> beanType, Method method) {
        return find(beanType, method) != null;
    }

    @Override
    public Object invoke(Invocation invocation) throws Throwable {
        var annotation = find(invocation.getBeanType(), invocation.getMethod());
        var transactions = manager.getObject();
        TransactionStatus status = transactions.getTransaction(new TransactionDefinition(annotation.propagation(),
                annotation.isolation(), annotation.readOnly(),
                annotation.timeout() < 0 ? null : Duration.ofSeconds(annotation.timeout())));
        Object result;
        try {
            result = invocation.proceed();
        } catch (Throwable e) {
            if (!isRollback(annotation, e)) {
                transactions.commit(status);
            } else {
                transactions.rollback(status);
            }
            throw e;
        }
        transactions.commit(status);
        return result;
    }

    /** As in Spring, the rule for the closest superclass of the exception applies. */
    static boolean isRollback(Transactional annotation, Throwable exception) {
        for (Class<?> type = exception.getClass(); type != Object.class; type = type.getSuperclass()) {
            if (List.of(annotation.rollbackFor()).contains(type)) {
                return true;
            }
            if (List.of(annotation.noRollbackFor()).contains(type)) {
                return false;
            }
        }
        return exception instanceof RuntimeException || exception instanceof Error;
    }
}
