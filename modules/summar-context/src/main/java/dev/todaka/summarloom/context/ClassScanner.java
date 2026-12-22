package dev.todaka.summarloom.context;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.lang.classfile.Annotation;
import java.lang.classfile.Attributes;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.net.JarURLConnection;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.jar.JarEntry;

/**
 * Finds the annotated classes in a package and those below. Reads class files instead of loading
 * classes, so that unrelated classes are never initialized and may even lack their dependencies.
 */
final class ClassScanner {

    private final ClassLoader classLoader;
    private final Map<String, Boolean> stereotypes = new HashMap<>();

    ClassScanner(ClassLoader classLoader) {
        this.classLoader = classLoader;
    }

    /** Returns the classes in alphabetical order. */
    List<Class<?>> scan(String basePackage) {
        String directory = basePackage.replace('.', '/') + "/";
        var names = new TreeSet<String>();
        try {
            for (URL root : Collections.list(classLoader.getResources(directory))) {
                switch (root.getProtocol()) {
                    case "file" -> scanDirectory(Path.of(root.toURI()), names);
                    case "jar" -> scanJar(root, directory, names);
                    default -> throw new BeansException("Cannot scan " + root);
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot scan the package " + basePackage, e);
        } catch (URISyntaxException e) {
            throw new BeansException("Cannot scan the package " + basePackage, e);
        }
        return names.stream().<Class<?>>map(this::load).toList();
    }

    private Class<?> load(String name) {
        try {
            return Class.forName(name, false, classLoader);
        } catch (ClassNotFoundException | LinkageError e) {
            throw new BeansException("Cannot load " + name, e);
        }
    }

    private void scanDirectory(Path directory, TreeSet<String> names) throws IOException {
        try (var files = Files.walk(directory)) {
            for (Path file : (Iterable<Path>) files.filter(ClassScanner::isClassFile)::iterator) {
                collect(Files.readAllBytes(file), names);
            }
        }
    }

    private static boolean isClassFile(Path path) {
        return isClassFile(path.toString());
    }

    private static boolean isClassFile(String name) {
        return name.endsWith(".class") && !name.endsWith("-info.class");
    }

    private void scanJar(URL root, String directory, TreeSet<String> names) throws IOException {
        URL jarUrl = ((JarURLConnection) root.openConnection()).getJarFileURL();
        try (var jar = new java.util.jar.JarFile(Path.of(URI.create(jarUrl.toString())).toFile())) {
            for (JarEntry entry : Collections.list(jar.entries())) {
                if (entry.getName().startsWith(directory) && isClassFile(entry.getName())) {
                    try (InputStream in = jar.getInputStream(entry)) {
                        collect(in.readAllBytes(), names);
                    }
                }
            }
        }
    }

    private void collect(byte[] classFile, TreeSet<String> names) {
        ClassModel model = ClassFile.of().parse(classFile);
        int excluded = ClassFile.ACC_INTERFACE | ClassFile.ACC_ABSTRACT | ClassFile.ACC_SYNTHETIC;
        if ((model.flags().flagsMask() & excluded) != 0) {
            return;
        }
        boolean annotated = model.findAttribute(Attributes.runtimeVisibleAnnotations()).stream()
                .flatMap(attribute -> attribute.annotations().stream())
                .anyMatch(this::isStereotype);
        if (annotated && isIndependent(model)) {
            names.add(model.thisClass().asInternalName().replace('/', '.'));
        }
    }

    private boolean isStereotype(Annotation annotation) {
        String descriptor = annotation.className().stringValue();
        return stereotypes.computeIfAbsent(descriptor, _ -> {
            String name = descriptor.substring(1, descriptor.length() - 1).replace('/', '.');
            if (name.startsWith("java.")) {
                return false;
            }
            try {
                Class<?> type = Class.forName(name, false, classLoader);
                return type == Component.class || type == ConfigurationProperties.class
                        || Annotations.isPresent(type, Component.class);
            } catch (ClassNotFoundException _) {
                // Annotations may be absent at runtime
                return false;
            }
        });
    }

    /** Inner and local classes cannot be created without an enclosing instance or method. */
    private static boolean isIndependent(ClassModel model) {
        if (model.findAttribute(Attributes.enclosingMethod()).isPresent()) {
            return false;
        }
        return model.findAttribute(Attributes.innerClasses()).stream()
                .flatMap(attribute -> attribute.classes().stream())
                .filter(inner -> inner.innerClass().equals(model.thisClass()))
                .allMatch(inner -> (inner.flagsMask() & ClassFile.ACC_STATIC) != 0);
    }

    /** Returns the position of each method in the source, which reflection does not guarantee to keep. */
    static Map<String, Integer> methodOrder(Class<?> type) {
        String resource = type.getName().substring(type.getName().lastIndexOf('.') + 1) + ".class";
        var order = new HashMap<String, Integer>();
        try (InputStream in = type.getResourceAsStream(resource)) {
            if (in != null) {
                for (var method : ClassFile.of().parse(in.readAllBytes()).methods()) {
                    order.putIfAbsent(method.methodName().stringValue(), order.size());
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return order;
    }
}
