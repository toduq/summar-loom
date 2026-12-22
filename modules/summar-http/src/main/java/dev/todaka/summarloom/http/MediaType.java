package dev.todaka.summarloom.http;

import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** A media type such as {@code text/plain;charset=UTF-8}, possibly with wildcards. */
public record MediaType(String type, String subtype, Map<String, String> parameters) {

    public static final String ALL_VALUE = "*/*";
    public static final String APPLICATION_FORM_URLENCODED_VALUE = "application/x-www-form-urlencoded";
    public static final String APPLICATION_JSON_VALUE = "application/json";
    public static final String APPLICATION_OCTET_STREAM_VALUE = "application/octet-stream";
    public static final String APPLICATION_XML_VALUE = "application/xml";
    public static final String IMAGE_PNG_VALUE = "image/png";
    public static final String TEXT_CSV_VALUE = "text/csv";
    public static final String TEXT_HTML_VALUE = "text/html";
    public static final String TEXT_PLAIN_VALUE = "text/plain";

    public static final MediaType ALL = parseMediaType(ALL_VALUE);
    public static final MediaType APPLICATION_FORM_URLENCODED = parseMediaType(APPLICATION_FORM_URLENCODED_VALUE);
    public static final MediaType APPLICATION_JSON = parseMediaType(APPLICATION_JSON_VALUE);
    public static final MediaType APPLICATION_OCTET_STREAM = parseMediaType(APPLICATION_OCTET_STREAM_VALUE);
    public static final MediaType APPLICATION_XML = parseMediaType(APPLICATION_XML_VALUE);
    public static final MediaType IMAGE_PNG = parseMediaType(IMAGE_PNG_VALUE);
    public static final MediaType TEXT_CSV = parseMediaType(TEXT_CSV_VALUE);
    public static final MediaType TEXT_HTML = parseMediaType(TEXT_HTML_VALUE);
    public static final MediaType TEXT_PLAIN = parseMediaType(TEXT_PLAIN_VALUE);

    public MediaType {
        if (!HttpHeaders.isToken(type) || !HttpHeaders.isToken(subtype)) {
            throw new IllegalArgumentException("Invalid media type");
        }
        type = type.toLowerCase(Locale.ROOT);
        subtype = subtype.toLowerCase(Locale.ROOT);
        parameters = Map.copyOf(parameters);
    }

    /** Parses a single media type. */
    public static MediaType parseMediaType(String text) {
        List<String> parts = split(text, ';');
        String[] types = parts.getFirst().split("/", -1);
        if (types.length != 2) {
            throw new IllegalArgumentException("Invalid media type");
        }
        var parameters = new LinkedHashMap<String, String>();
        for (String part : parts.subList(1, parts.size())) {
            if (part.isEmpty()) {
                continue;
            }
            int equals = part.indexOf('=');
            if (equals <= 0) {
                throw new IllegalArgumentException("Invalid media type parameter");
            }
            String value = part.substring(equals + 1).strip();
            if (value.length() >= 2 && value.startsWith("\"") && value.endsWith("\"")) {
                value = value.substring(1, value.length() - 1).replaceAll("\\\\(.)", "$1");
            }
            parameters.put(part.substring(0, equals).strip().toLowerCase(Locale.ROOT), value);
        }
        return new MediaType(types[0], types[1], parameters);
    }

    /** Parses the value of an Accept header and sorts it by preference. Refused types (q=0) are left out. */
    public static List<MediaType> parseAccept(String text) {
        var types = new ArrayList<MediaType>();
        for (String part : split(text, ',')) {
            if (!part.isEmpty()) {
                MediaType type = parseMediaType(part);
                if (type.quality() > 0) {
                    types.add(type);
                }
            }
        }
        types.sort(Comparator.comparingDouble(MediaType::quality)
                .thenComparing(t -> !t.type.equals("*"))
                .thenComparing(t -> !t.subtype.equals("*"))
                .reversed());
        return types;
    }

    private static List<String> split(String text, char separator) {
        var parts = new ArrayList<String>();
        boolean quoted = false;
        int start = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (quoted && c == '\\') {
                i++;
            } else if (c == '"') {
                quoted = !quoted;
            } else if (c == separator && !quoted) {
                parts.add(text.substring(start, i).strip());
                start = i + 1;
            }
        }
        parts.add(text.substring(start).strip());
        return parts;
    }

    private double quality() {
        try {
            return Double.parseDouble(parameters.getOrDefault("q", "1"));
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Invalid quality value", e);
        }
    }

    /** Tells whether the other type is covered by this one. Parameters are not considered. */
    public boolean includes(MediaType other) {
        if (type.equals("*")) {
            return true;
        }
        return type.equals(other.type) && (subtype.equals("*") || subtype.equals(other.subtype));
    }

    public boolean isCompatibleWith(MediaType other) {
        return includes(other) || other.includes(this);
    }

    public boolean isConcrete() {
        return !type.equals("*") && !subtype.equals("*");
    }

    /** Tells whether this is application/json or a type with the +json suffix. */
    public boolean isJson() {
        return type.equals("application") && (subtype.equals("json") || subtype.endsWith("+json"));
    }

    /** Returns the charset parameter, or the default if there is none. */
    public Charset charset(Charset defaultCharset) {
        String name = parameters.get("charset");
        return name == null ? defaultCharset : Charset.forName(name);
    }

    @Override
    public String toString() {
        var text = new StringBuilder(type).append('/').append(subtype);
        parameters.forEach((name, value) -> {
            text.append(';').append(name).append('=');
            if (HttpHeaders.isToken(value)) {
                text.append(value);
            } else {
                text.append('"').append(value.replace("\\", "\\\\").replace("\"", "\\\"")).append('"');
            }
        });
        return text.toString();
    }
}
