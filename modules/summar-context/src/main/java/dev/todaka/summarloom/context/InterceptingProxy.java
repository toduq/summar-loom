package dev.todaka.summarloom.context;

import java.lang.classfile.ClassFile;
import java.lang.classfile.CodeBuilder;
import java.lang.classfile.TypeKind;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.MethodTypeDesc;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/** Generates subclasses whose methods call {@link MethodInterceptor}s first. */
final class InterceptingProxy {

    /** One function for each intercepted method, which receives the arguments and returns the result. */
    private static final String HOOKS = "summar$hooks";
    /** Calls the original method with the number that follows. */
    private static final String ORIGINAL = "summar$original$";

    private static final ClassDesc FUNCTION = ClassDesc.of("java.util.function.Function");
    private static final ClassDesc FUNCTIONS = FUNCTION.arrayType();

    private InterceptingProxy() {}

    static Map<Method, List<MethodInterceptor>> interceptedMethods(Class<?> type,
            List<MethodInterceptor> interceptors) {
        var intercepted = new LinkedHashMap<Method, List<MethodInterceptor>>();
        if (!interceptors.isEmpty()) {
            for (Method method : Annotations.methods(type)) {
                var matching = interceptors.stream().filter(interceptor -> interceptor.matches(type, method)).toList();
                if (!matching.isEmpty()) {
                    intercepted.put(method, matching);
                }
            }
        }
        return intercepted;
    }

    static Object create(Constructor<?> constructor, Object[] arguments,
            Map<Method, List<MethodInterceptor>> intercepted) throws ReflectiveOperationException {
        Class<?> type = constructor.getDeclaringClass();
        var methods = List.copyOf(intercepted.keySet());
        Class<?> proxy = generate(type, methods);
        MethodHandles.Lookup lookup = MethodHandles.privateLookupIn(proxy, MethodHandles.lookup());
        var hooks = new Function<?, ?>[methods.size()];
        Constructor<?> proxyConstructor = proxy.getDeclaredConstructor(constructor.getParameterTypes());
        proxyConstructor.setAccessible(true);
        Object instance = proxyConstructor.newInstance(arguments);
        for (int i = 0; i < hooks.length; i++) {
            Method method = methods.get(i);
            MethodHandle original = lookup.findVirtual(proxy, ORIGINAL + i,
                    MethodType.methodType(method.getReturnType(), method.getParameterTypes()));
            original = original.bindTo(instance).asSpreader(Object[].class, method.getParameterCount())
                    .asType(MethodType.methodType(Object.class, Object[].class));
            hooks[i] = new Hook(type, method, original, intercepted.get(method));
        }
        // Until here, such as in constructors, the methods run without interceptors
        var field = proxy.getDeclaredField(HOOKS);
        field.setAccessible(true);
        field.set(instance, hooks);
        return instance;
    }

    private record Hook(Class<?> type, Method method, MethodHandle original, List<MethodInterceptor> interceptors)
            implements Function<Object[], Object> {

        @Override
        public Object apply(Object[] arguments) {
            try {
                return new Call(this, arguments, 0).proceed();
            } catch (Throwable e) {
                throw sneaky(e);
            }
        }

        /** Throws checked exceptions unchanged, because the intercepted method may declare them. */
        @SuppressWarnings("unchecked") // The cast is erased
        private static <E extends Throwable> RuntimeException sneaky(Throwable e) throws E {
            throw (E) e;
        }
    }

    private record Call(Hook hook, Object[] arguments, int next) implements MethodInterceptor.Invocation {

        @Override
        public Class<?> getBeanType() {
            return hook.type;
        }

        @Override
        public Method getMethod() {
            return hook.method;
        }

        @Override
        public Object proceed() throws Throwable {
            if (next < hook.interceptors.size()) {
                return hook.interceptors.get(next).invoke(new Call(hook, arguments, next + 1));
            }
            return (Object) hook.original.invokeExact(arguments);
        }
    }

    private static Class<?> generate(Class<?> type, List<Method> methods) {
        if (Modifier.isFinal(type.getModifiers())) {
            throw new BeansException(type.getName() + " must not be final, because " + methods.getFirst()
                    + " has to be intercepted");
        }
        for (Method method : methods) {
            if ((method.getModifiers() & (Modifier.PRIVATE | Modifier.FINAL | Modifier.STATIC)) != 0) {
                throw new BeansException(method + " must not be private, final, or static, "
                        + "because it has to be intercepted");
            }
        }
        ClassDesc name = ClassDesc.of(type.getName() + "$$SummarIntercepted");
        return ConfigurationProxy.define(type, ClassFile.of().build(name, builder -> {
            builder.withSuperclass(ConfigurationProxy.desc(type));
            builder.withFlags(ClassFile.ACC_SUPER | ClassFile.ACC_SYNTHETIC);
            builder.withField(HOOKS, FUNCTIONS, ClassFile.ACC_PRIVATE | ClassFile.ACC_SYNTHETIC);
            ConfigurationProxy.addConstructors(builder, type);
            for (int i = 0; i < methods.size(); i++) {
                int index = i;
                Method method = methods.get(i);
                TypeKind result = TypeKind.from(method.getReturnType());
                MethodTypeDesc signature =
                        ConfigurationProxy.signature(ConfigurationProxy.desc(method.getReturnType()), method);
                // Synthetic, so that annotations are looked up on the original method
                int access = method.getModifiers() & (ClassFile.ACC_PUBLIC | ClassFile.ACC_PROTECTED)
                        | ClassFile.ACC_SYNTHETIC;
                builder.withMethodBody(ORIGINAL + i, signature, ClassFile.ACC_SYNTHETIC,
                        code -> callOriginal(code, method, type, signature, result));
                builder.withMethodBody(method.getName(), signature, access, code -> {
                    code.aload(0).getfield(name, HOOKS, FUNCTIONS)
                            .ifThen(java.lang.classfile.Opcode.IFNULL,
                                    none -> callOriginal(none, method, type, signature, result));
                    code.aload(0).getfield(name, HOOKS, FUNCTIONS).loadConstant(index).aaload();
                    boxParameters(code, method);
                    code.invokeinterface(FUNCTION, "apply",
                            MethodTypeDesc.of(ConstantDescs.CD_Object, ConstantDescs.CD_Object));
                    returnUnboxed(code, method.getReturnType(), result);
                });
            }
        }));
    }

    private static void callOriginal(CodeBuilder code, Method method, Class<?> type, MethodTypeDesc signature,
            TypeKind result) {
        ConfigurationProxy.loadThisAndParameters(code, method);
        code.invokespecial(ConfigurationProxy.desc(type), method.getName(), signature).return_(result);
    }

    private static void boxParameters(CodeBuilder code, Method method) {
        Class<?>[] types = method.getParameterTypes();
        code.loadConstant(types.length).anewarray(ConstantDescs.CD_Object);
        for (int i = 0; i < types.length; i++) {
            code.dup().loadConstant(i).loadLocal(TypeKind.from(types[i]), code.parameterSlot(i));
            if (types[i].isPrimitive()) {
                ClassDesc box = box(types[i]);
                code.invokestatic(box, "valueOf", MethodTypeDesc.of(box, ConfigurationProxy.desc(types[i])));
            }
            code.aastore();
        }
    }

    private static void returnUnboxed(CodeBuilder code, Class<?> type, TypeKind result) {
        if (type == void.class) {
            code.pop().return_();
        } else if (type.isPrimitive()) {
            code.checkcast(box(type))
                    .invokevirtual(box(type), type.getName() + "Value", MethodTypeDesc.of(ConfigurationProxy.desc(type)))
                    .return_(result);
        } else {
            code.checkcast(ConfigurationProxy.desc(type)).areturn();
        }
    }

    private static ClassDesc box(Class<?> primitive) {
        return ConfigurationProxy.desc(MethodType.methodType(primitive).wrap().returnType());
    }
}
