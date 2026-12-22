package dev.todaka.summarloom.context;

import java.lang.classfile.ClassBuilder;
import java.lang.classfile.ClassFile;
import java.lang.classfile.CodeBuilder;
import java.lang.classfile.TypeKind;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.MethodTypeDesc;
import java.lang.invoke.MethodHandles;
import java.lang.reflect.Constructor;
import java.lang.reflect.Executable;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.function.Function;

/**
 * Generates subclasses of {@link Configuration} classes. Their {@link Bean} methods first ask the
 * container for the shared bean, so that a plain method call between them yields the same instance
 * as an injection.
 */
final class ConfigurationProxy {

    /** Receives the name of a method. Returns the bean, or null to run the original method. */
    private static final String HOOK = "summar$hook";

    private static final ClassDesc FUNCTION = ClassDesc.of("java.util.function.Function");

    private static final ClassValue<Class<?>> PROXIES = new ClassValue<>() {
        @Override
        protected Class<?> computeValue(Class<?> type) {
            return generate(type);
        }
    };

    private ConfigurationProxy() {}

    static boolean isNeeded(Class<?> type) {
        var configuration = Annotations.find(type, Configuration.class);
        return configuration != null && configuration.proxyBeanMethods()
                && Annotations.methods(type).stream().anyMatch(ConfigurationProxy::isOverridden);
    }

    private static boolean isOverridden(Method method) {
        return method.isAnnotationPresent(Bean.class) && !Modifier.isStatic(method.getModifiers());
    }

    /** Creates an instance of the subclass that corresponds to the constructor. */
    static Object create(Constructor<?> constructor, Object[] arguments, Function<String, Object> hook)
            throws ReflectiveOperationException {
        Class<?> proxy = PROXIES.get(constructor.getDeclaringClass());
        Constructor<?> proxyConstructor = proxy.getDeclaredConstructor(constructor.getParameterTypes());
        proxyConstructor.setAccessible(true);
        Object instance = proxyConstructor.newInstance(arguments);
        var field = proxy.getDeclaredField(HOOK);
        field.setAccessible(true);
        field.set(instance, hook);
        return instance;
    }

    private static Class<?> generate(Class<?> type) {
        if (Modifier.isFinal(type.getModifiers())) {
            throw new BeansException("@Configuration class " + type.getName()
                    + " must not be final, unless it sets proxyBeanMethods = false");
        }
        ClassDesc superclass = desc(type);
        ClassDesc name = ClassDesc.of(type.getName() + "$$Summar");
        byte[] classFile = ClassFile.of().build(name, builder -> {
            builder.withSuperclass(superclass);
            builder.withFlags(ClassFile.ACC_SUPER | ClassFile.ACC_SYNTHETIC);
            builder.withField(HOOK, FUNCTION, ClassFile.ACC_PRIVATE | ClassFile.ACC_SYNTHETIC);
            addConstructors(builder, type);
            for (Method method : Annotations.methods(type)) {
                if (isOverridden(method)) {
                    override(builder, name, superclass, method);
                }
            }
        });
        return define(type, classFile);
    }

    /** Adds a constructor for each one of the superclass that a class in the same package can call. */
    static void addConstructors(ClassBuilder builder, Class<?> type) {
        for (Constructor<?> constructor : type.getDeclaredConstructors()) {
            if (Modifier.isPrivate(constructor.getModifiers())) {
                continue;
            }
            MethodTypeDesc signature = signature(ConstantDescs.CD_void, constructor);
            builder.withMethodBody(ConstantDescs.INIT_NAME, signature, 0, code -> {
                loadThisAndParameters(code, constructor);
                code.invokespecial(desc(type), ConstantDescs.INIT_NAME, signature).return_();
            });
        }
    }

    /** Defines a class in the same package as the type. */
    static Class<?> define(Class<?> type, byte[] classFile) {
        try {
            ConfigurationProxy.class.getModule().addReads(type.getModule());
            return MethodHandles.privateLookupIn(type, MethodHandles.lookup()).defineClass(classFile);
        } catch (IllegalAccessException e) {
            throw new BeansException("Cannot extend " + type.getName() + "; its package must be open to "
                    + ConfigurationProxy.class.getModule().getName(), e);
        }
    }

    private static void override(ClassBuilder builder, ClassDesc proxy, ClassDesc superclass,
            Method method) {
        int modifiers = method.getModifiers();
        if (Modifier.isPrivate(modifiers) || Modifier.isFinal(modifiers)) {
            throw new BeansException("@Bean method " + method + " must not be private or final");
        }
        ClassDesc returnType = desc(method.getReturnType());
        MethodTypeDesc signature = signature(returnType, method);
        int access = modifiers & (ClassFile.ACC_PUBLIC | ClassFile.ACC_PROTECTED);
        builder.withMethodBody(method.getName(), signature, access, code -> {
            int bean = code.allocateLocal(TypeKind.REFERENCE);
            code.aload(0).getfield(proxy, HOOK, FUNCTION)
                    .loadConstant(method.getName())
                    .invokeinterface(FUNCTION, "apply",
                            MethodTypeDesc.of(ConstantDescs.CD_Object, ConstantDescs.CD_Object))
                    .astore(bean)
                    .aload(bean)
                    .ifThen(java.lang.classfile.Opcode.IFNONNULL,
                            found -> found.aload(bean).checkcast(returnType).areturn());
            loadThisAndParameters(code, method);
            code.invokespecial(superclass, method.getName(), signature).areturn();
        });
    }

    static void loadThisAndParameters(CodeBuilder code, Executable executable) {
        code.aload(0);
        Class<?>[] types = executable.getParameterTypes();
        for (int i = 0; i < types.length; i++) {
            code.loadLocal(TypeKind.from(types[i]), code.parameterSlot(i));
        }
    }

    static MethodTypeDesc signature(ClassDesc returnType, Executable executable) {
        return MethodTypeDesc.of(returnType,
                Arrays.stream(executable.getParameterTypes()).map(ConfigurationProxy::desc).toArray(ClassDesc[]::new));
    }

    static ClassDesc desc(Class<?> type) {
        return ClassDesc.ofDescriptor(type.descriptorString());
    }
}
