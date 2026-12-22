package dev.todaka.summarloom.web;

import dev.todaka.summarloom.context.Annotations;
import dev.todaka.summarloom.http.HttpHeaders;
import dev.todaka.summarloom.http.MediaType;
import dev.todaka.summarloom.http.ResponseEntity;
import dev.todaka.summarloom.http.server.HttpServerRequest;
import dev.todaka.summarloom.http.server.HttpServerResponse;
import dev.todaka.summarloom.json.JsonMapper;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Turns the return values of controller methods into responses. */
final class ResponseWriter {

    private static final MediaType TEXT_UTF8 =
            new MediaType("text", "plain", Map.of("charset", StandardCharsets.UTF_8.name()));

    private final JsonMapper json;

    ResponseWriter(JsonMapper json) {
        this.json = json;
    }

    /** @param produces the types declared by the mapping, possibly none */
    void write(Object result, Method method, List<MediaType> produces, HttpServerRequest request,
            HttpServerResponse response) throws IOException {
        var status = Annotations.find(method, ResponseStatus.class);
        if (status == null) {
            status = Annotations.find(method.getDeclaringClass(), ResponseStatus.class);
        }
        if (status != null) {
            response.setStatus(status.value());
        }
        if (result instanceof ResponseEntity<?> entity) {
            response.setStatus(entity.getStatusCode());
            response.getHeaders().putAll(entity.getHeaders());
            result = entity.getBody();
        }
        if (result instanceof Optional<?> optional) {
            result = optional.orElse(null);
        }
        if (result != null) {
            writeBody(result, produces, request, response);
        }
    }

    private void writeBody(Object body, List<MediaType> produces, HttpServerRequest request,
            HttpServerResponse response) throws IOException {
        List<MediaType> accepted = accepted(request);
        HttpHeaders headers = response.getHeaders();
        MediaType declared = headers.getContentType() != null ? headers.getContentType()
                : produces.isEmpty() ? null : preferred(produces, accepted);
        switch (body) {
            case byte[] bytes -> {
                headers.setContentType(declared == null ? MediaType.APPLICATION_OCTET_STREAM : declared);
                response.getOutputStream().write(bytes);
            }
            case InputStream stream -> {
                headers.setContentType(declared == null ? MediaType.APPLICATION_OCTET_STREAM : declared);
                try (stream) {
                    stream.transferTo(response.getOutputStream());
                }
            }
            case StreamingResponseBody stream -> {
                if (declared != null) {
                    headers.setContentType(declared);
                }
                stream.writeTo(response.getOutputStream());
            }
            case CharSequence text when declared == null || !declared.isJson() -> {
                // Never chosen by the Accept header, which would allow clients to turn text into HTML
                MediaType type = declared == null ? TEXT_UTF8 : withCharset(declared);
                headers.setContentType(type);
                Charset charset = type.charset(StandardCharsets.UTF_8);
                response.getOutputStream().write(text.toString().getBytes(charset));
            }
            // As in Spring, a text with a JSON type is taken to be JSON already
            case CharSequence text -> {
                headers.setContentType(declared);
                response.getOutputStream().write(text.toString().getBytes(StandardCharsets.UTF_8));
            }
            default -> {
                MediaType type = declared == null ? MediaType.APPLICATION_JSON : declared;
                if (!type.isJson()) {
                    throw new IllegalStateException("Cannot write " + body.getClass().getName() + " as " + type);
                }
                if (declared == null && accepted.stream().noneMatch(accept -> accept.isCompatibleWith(type))) {
                    throw new HttpMediaTypeNotAcceptableException();
                }
                // Converted completely before anything is sent, so that failures are still reported
                byte[] bytes = json.writeValueAsBytes(body);
                headers.setContentType(type);
                response.getOutputStream().write(bytes);
            }
        }
    }

    /** Returns the types of the Accept header in the order of preference. */
    static List<MediaType> accepted(HttpServerRequest request) {
        List<String> values = request.getHeaders().get(HttpHeaders.ACCEPT);
        if (values.isEmpty()) {
            return List.of(MediaType.ALL);
        }
        try {
            return MediaType.parseAccept(String.join(",", values));
        } catch (IllegalArgumentException _) {
            throw new HttpMediaTypeNotAcceptableException();
        }
    }

    private static MediaType preferred(List<MediaType> produces, List<MediaType> accepted) {
        for (MediaType accept : accepted) {
            for (MediaType type : produces) {
                if (type.isCompatibleWith(accept)) {
                    return type;
                }
            }
        }
        return produces.getFirst();
    }

    private static MediaType withCharset(MediaType type) {
        if (type.parameters().containsKey("charset") || !type.type().equals("text")) {
            return type;
        }
        return new MediaType(type.type(), type.subtype(), Map.of("charset", StandardCharsets.UTF_8.name()));
    }
}
