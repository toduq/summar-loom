package dev.todaka.summarloom.context;

import java.io.IOException;
import java.io.InputStream;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;

/**
 * Reads the configuration in the order of Spring Boot. From the highest to the lowest precedence:
 * command line, system properties, environment variables, profile-specific files, other files, and
 * the defaults given by the application. Files outside the application win over those inside.
 */
final class StandardEnvironment implements Environment {

    private static final String ACTIVE_PROFILES = "summar.profiles.active";
    private static final String ON_PROFILE = "summar.config.activate.on-profile";

    private final List<PropertySource> sources = new ArrayList<>();
    private final List<String> activeProfiles;

    StandardEnvironment(ClassLoader classLoader, List<String> arguments, Map<String, String> environmentVariables,
            Path directory, Map<String, String> defaults) {
        sources.add(PropertySource.of(parseArguments(arguments)));
        var systemProperties = new LinkedHashMap<String, String>();
        System.getProperties().stringPropertyNames()
                .forEach(name -> systemProperties.put(name, System.getProperty(name)));
        sources.add(PropertySource.of(systemProperties));
        sources.add(PropertySource.ofEnvironmentVariables(environmentVariables));

        var files = new ConfigFiles(classLoader, directory);
        int position = sources.size();
        for (Map<String, String> document : files.load("application", List.of())) {
            sources.add(position, PropertySource.of(document));
        }
        sources.add(PropertySource.of(defaults));

        String profiles = getProperty(ACTIVE_PROFILES, "");
        activeProfiles = profiles.isBlank() ? List.of() : List.of(profiles.strip().split("\\s*,\\s*"));
        if (!activeProfiles.isEmpty()) {
            // Reload the general files, because some of their documents may depend on a profile
            sources.subList(position, sources.size() - 1).clear();
            for (Map<String, String> document : files.load("application", activeProfiles)) {
                sources.add(position, PropertySource.of(document));
            }
            for (String profile : activeProfiles) {
                for (Map<String, String> document : files.load("application-" + profile, activeProfiles)) {
                    sources.add(position, PropertySource.of(document));
                }
            }
        }
    }

    private static Map<String, String> parseArguments(List<String> arguments) {
        var properties = new LinkedHashMap<String, String>();
        for (String argument : arguments) {
            if (argument.startsWith("--") && argument.length() > 2) {
                int equals = argument.indexOf('=');
                properties.put(argument.substring(2, equals < 0 ? argument.length() : equals),
                        equals < 0 ? "" : argument.substring(equals + 1));
            }
        }
        return properties;
    }

    private record ConfigFiles(ClassLoader classLoader, Path directory) {

        /** Returns the matching documents, those with the lowest precedence first. */
        List<Map<String, String>> load(String name, List<String> profiles) {
            var documents = new ArrayList<Map<String, String>>();
            try {
                for (String location : List.of("", "config/")) {
                    for (String extension : List.of(".yaml", ".yml", ".properties")) {
                        String resource = location + name + extension;
                        try (InputStream in = classLoader.getResourceAsStream(resource)) {
                            if (in != null) {
                                documents.addAll(parse("classpath:" + resource, in.readAllBytes()));
                            }
                        }
                    }
                }
                for (String location : List.of("", "config/")) {
                    for (String extension : List.of(".yaml", ".yml", ".properties")) {
                        Path file = directory.resolve(location + name + extension);
                        if (Files.isRegularFile(file)) {
                            documents.addAll(parse(file.toString(), Files.readAllBytes(file)));
                        }
                    }
                }
            } catch (IOException e) {
                throw new java.io.UncheckedIOException("Cannot read the configuration", e);
            }
            documents.removeIf(document -> {
                String condition = document.get(ON_PROFILE);
                return condition != null && !matchesProfiles(condition.split(","), profiles);
            });
            return documents;
        }

        private static List<Map<String, String>> parse(String source, byte[] content) throws IOException {
            String text = new String(content, StandardCharsets.UTF_8);
            if (!source.endsWith(".properties")) {
                return YamlParser.parse(source, text);
            }
            var properties = new Properties();
            properties.load(new StringReader(text));
            var document = new LinkedHashMap<String, String>();
            properties.stringPropertyNames().forEach(name -> document.put(name, properties.getProperty(name)));
            return List.of(document);
        }
    }

    static boolean matchesProfiles(String[] conditions, List<String> activeProfiles) {
        for (String condition : conditions) {
            String profile = condition.strip();
            boolean negated = profile.startsWith("!");
            if (activeProfiles.contains(negated ? profile.substring(1) : profile) != negated) {
                return true;
            }
        }
        return false;
    }

    Binder binder() {
        return new Binder(sources, this::resolvePlaceholders);
    }

    @Override
    public String getProperty(String name) {
        return getProperty(name, new HashSet<>());
    }

    private String getProperty(String name, Set<String> resolving) {
        String canonical = PropertySource.canonical(name);
        for (PropertySource source : sources) {
            String value = source.get(canonical);
            if (value != null) {
                if (!resolving.add(canonical)) {
                    throw new IllegalArgumentException("Circular placeholder '" + name + "'");
                }
                String resolved = resolve(value, resolving);
                resolving.remove(canonical);
                return resolved;
            }
        }
        return null;
    }

    @Override
    @SuppressWarnings("unchecked") // The conversion returns an instance of the type, which may be primitive
    public <T> T getProperty(String name, Class<T> type) {
        String value = getProperty(name);
        try {
            return value == null ? null : (T) ConversionService.convert(value, type);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Invalid property '" + name + "': " + e.getMessage(), e);
        }
    }

    @Override
    public String resolvePlaceholders(String text) {
        return resolve(text, new HashSet<>());
    }

    private String resolve(String text, Set<String> resolving) {
        int start = text.indexOf("${");
        if (start < 0) {
            return text;
        }
        int end = findEnd(text, start + 2);
        if (end < 0) {
            return text;
        }
        String placeholder = text.substring(start + 2, end);
        int colon = placeholder.indexOf(':');
        String name = colon < 0 ? placeholder : placeholder.substring(0, colon);
        String value = getProperty(name.strip(), resolving);
        if (value == null) {
            if (colon < 0) {
                throw new IllegalArgumentException("Could not resolve placeholder '" + name + "'");
            }
            value = resolve(placeholder.substring(colon + 1), resolving);
        }
        return text.substring(0, start) + value + resolve(text.substring(end + 1), resolving);
    }

    /** Finds the brace that closes a placeholder, which may contain others in its default. */
    private static int findEnd(String text, int start) {
        int depth = 0;
        for (int i = start; i < text.length(); i++) {
            if (text.startsWith("${", i)) {
                depth++;
            } else if (text.charAt(i) == '}' && depth-- == 0) {
                return i;
            }
        }
        return -1;
    }

    @Override
    public List<String> getActiveProfiles() {
        return activeProfiles;
    }
}
