package dev.todaka.summarloom.web;

import dev.todaka.summarloom.json.JsonMapper;
import dev.todaka.summarloom.web.validation.ConstraintViolation;
import dev.todaka.summarloom.web.validation.Validator;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Parameter;
import java.util.ArrayList;
import java.util.List;

/** A method of a bean whose arguments are taken from a request. Checked completely at startup. */
final class InvocableMethod {

    private final Object bean;
    private final Method method;
    private final Parameter[] parameters;
    private final List<ArgumentResolver> resolvers = new ArrayList<>();

    /** @param exceptionHandler whether exceptions are allowed as parameters */
    InvocableMethod(Object bean, Method method, JsonMapper json, List<HandlerMethodArgumentResolver> custom,
            boolean exceptionHandler) {
        this.bean = bean;
        this.method = method;
        this.parameters = method.getParameters();
        for (int i = 0; i < parameters.length; i++) {
            resolvers.add(ArgumentResolver.create(parameters[i], method.getGenericParameterTypes()[i], json,
                    custom, exceptionHandler));
        }
        method.setAccessible(true);
    }

    Method method() {
        return method;
    }

    HandlerMethod toHandlerMethod() {
        return new HandlerMethod(bean, method);
    }

    /** Calls the method and passes on its exceptions unchanged. */
    Object invoke(RequestContext context) throws Exception {
        var arguments = new Object[parameters.length];
        List<ConstraintViolation> violations = null;
        for (int i = 0; i < parameters.length; i++) {
            arguments[i] = resolvers.get(i).resolve(context);
            if (Validator.isConstrained(parameters[i])) {
                var found = Validator.validate(arguments[i], parameters[i], parameters[i].getName());
                if (!found.isEmpty()) {
                    violations = violations == null ? new ArrayList<>() : violations;
                    violations.addAll(found);
                }
            }
        }
        if (violations != null) {
            throw new HandlerMethodValidationException(violations);
        }
        try {
            return method.invoke(bean, arguments);
        } catch (InvocationTargetException e) {
            switch (e.getCause()) {
                case Exception exception -> throw exception;
                case Error error -> throw error;
                default -> throw e;
            }
        }
    }

    @Override
    public String toString() {
        return method.getDeclaringClass().getSimpleName() + "." + method.getName() + "()";
    }
}
