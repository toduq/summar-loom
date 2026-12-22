package dev.todaka.summarloom.logging;

import java.text.MessageFormat;
import java.util.Map;
import java.util.MissingResourceException;
import java.util.ResourceBundle;

/**
 * Directs messages for {@link System.Logger} here, which the JDK and Summar Loom itself use. The JDK
 * finds this class through {@link java.util.ServiceLoader}.
 */
public final class SystemLoggerFinder extends System.LoggerFinder {

    @Override
    public System.Logger getLogger(String name, Module module) {
        return new Adapter(LoggingSystem.getLogger(name));
    }

    private record Adapter(Logger logger) implements System.Logger {

        private static dev.todaka.summarloom.logging.Level convert(Level level) {
            return switch (level) {
                case ALL, TRACE -> dev.todaka.summarloom.logging.Level.TRACE;
                case DEBUG -> dev.todaka.summarloom.logging.Level.DEBUG;
                case INFO -> dev.todaka.summarloom.logging.Level.INFO;
                case WARNING -> dev.todaka.summarloom.logging.Level.WARN;
                case ERROR -> dev.todaka.summarloom.logging.Level.ERROR;
                case OFF -> dev.todaka.summarloom.logging.Level.OFF;
            };
        }

        @Override
        public String getName() {
            return logger.getName();
        }

        @Override
        public boolean isLoggable(Level level) {
            return logger.isEnabled(convert(level));
        }

        @Override
        public void log(Level level, ResourceBundle bundle, String message, Throwable thrown) {
            if (isLoggable(level)) {
                logger.log(convert(level), translate(bundle, message), thrown, Map.of());
            }
        }

        @Override
        public void log(Level level, ResourceBundle bundle, String format, Object... parameters) {
            if (!isLoggable(level)) {
                return;
            }
            String message = translate(bundle, format);
            if (message != null && parameters != null && parameters.length > 0) {
                try {
                    message = MessageFormat.format(message, parameters);
                } catch (RuntimeException _) {
                    // Better an unformatted message than none
                }
            }
            logger.log(convert(level), message, null, Map.of());
        }

        private static String translate(ResourceBundle bundle, String key) {
            try {
                return bundle == null || key == null ? key : bundle.getString(key);
            } catch (MissingResourceException | ClassCastException _) {
                return key;
            }
        }
    }
}
