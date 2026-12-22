package dev.todaka.summarloom.web;

import dev.todaka.summarloom.context.BindException;
import dev.todaka.summarloom.context.Binder;
import dev.todaka.summarloom.context.ConversionService;
import dev.todaka.summarloom.core.Types;
import dev.todaka.summarloom.http.HttpCookie;
import dev.todaka.summarloom.http.HttpHeaders;
import dev.todaka.summarloom.http.HttpMethod;
import dev.todaka.summarloom.http.MediaType;
import dev.todaka.summarloom.http.server.HttpServerRequest;
import dev.todaka.summarloom.http.server.HttpServerResponse;
import dev.todaka.summarloom.json.JsonException;
import dev.todaka.summarloom.json.JsonMapper;
import dev.todaka.summarloom.web.validation.Valid;
import dev.todaka.summarloom.web.validation.Validator;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Parameter;
import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Takes the value of one method parameter from a request. */
@FunctionalInterface
interface ArgumentResolver {

    Object resolve(RequestContext context) throws Exception;

    /** Finds values by name. Returns an empty list if there is none. */
    @FunctionalInterface
    interface Lookup {
        List<String> find(RequestContext context, String name) throws IOException;
    }

    /** Selects the resolver at startup, so that unsupported parameters are found early. */
    static ArgumentResolver create(Parameter parameter, Type type, JsonMapper json,
            List<HandlerMethodArgumentResolver> custom, boolean exceptionHandler) {
        Class<?> raw = parameter.getType();
        if (raw == HttpServerRequest.class) {
            return RequestContext::request;
        } else if (raw == HttpServerResponse.class) {
            return RequestContext::response;
        } else if (raw == HttpSession.class) {
            return context -> HttpSession.getSession(context.request());
        } else if (raw == HttpHeaders.class) {
            return context -> context.request().getHeaders();
        } else if (raw == HttpMethod.class) {
            return context -> context.request().getMethod();
        } else if (raw == InputStream.class) {
            return context -> context.request().getInputStream();
        } else if (raw == OutputStream.class) {
            return context -> context.response().getOutputStream();
        } else if (exceptionHandler && Throwable.class.isAssignableFrom(raw)) {
            return RequestContext::exception;
        }

        var pathVariable = parameter.getAnnotation(PathVariable.class);
        if (pathVariable != null) {
            if (raw == Map.class && pathVariable.value().isEmpty() && pathVariable.name().isEmpty()) {
                return RequestContext::pathVariables;
            }
            return named(parameter, type, "path variable", pathVariable.value(), pathVariable.name(),
                    pathVariable.required(), RequestParam.NO_DEFAULT, (context, name) -> {
                        String value = context.pathVariables().get(name);
                        return value == null ? List.of() : List.of(value);
                    });
        }
        var requestParam = parameter.getAnnotation(RequestParam.class);
        if (requestParam != null) {
            if (raw == Map.class && requestParam.value().isEmpty() && requestParam.name().isEmpty()) {
                return allParameters(type);
            }
            return named(parameter, type, "request parameter", requestParam.value(), requestParam.name(),
                    requestParam.required(), requestParam.defaultValue(), ArgumentResolver::requestParameter);
        }
        var requestHeader = parameter.getAnnotation(RequestHeader.class);
        if (requestHeader != null) {
            return named(parameter, type, "header", requestHeader.value(), requestHeader.name(),
                    requestHeader.required(), requestHeader.defaultValue(),
                    (context, name) -> context.request().getHeaders().get(name));
        }
        var cookieValue = parameter.getAnnotation(CookieValue.class);
        if (cookieValue != null) {
            return named(parameter, type, "cookie", cookieValue.value(), cookieValue.name(),
                    cookieValue.required(), cookieValue.defaultValue(),
                    (context, name) -> context.request().getCookies().stream()
                            .filter(cookie -> cookie.name().equals(name)).map(HttpCookie::value).limit(1).toList());
        }
        var requestAttribute = parameter.getAnnotation(RequestAttribute.class);
        if (requestAttribute != null) {
            return attribute(parameter, requestAttribute);
        }
        var requestBody = parameter.getAnnotation(RequestBody.class);
        if (requestBody != null) {
            return validating(parameter, body(type, raw, requestBody.required(), json));
        }
        // Before the parameters of the request, so that clients can never supply such a value themselves
        if (!parameter.isAnnotationPresent(ModelAttribute.class)) {
            for (HandlerMethodArgumentResolver resolver : custom) {
                if (resolver.supportsParameter(parameter)) {
                    return context -> resolver.resolveArgument(parameter, context.request());
                }
            }
        }
        if (!parameter.isAnnotationPresent(ModelAttribute.class) && ConversionService.canConvert(type)) {
            // As in Spring, simple parameters without an annotation are optional request parameters
            return named(parameter, type, "request parameter", "", "", raw.isPrimitive(),
                    RequestParam.NO_DEFAULT, ArgumentResolver::requestParameter);
        }
        if (raw.isInterface() || raw.isArray() || raw.getName().startsWith("java.")) {
            throw new IllegalStateException("Unsupported parameter " + parameter + " of "
                    + parameter.getDeclaringExecutable());
        }
        return validating(parameter, context -> {
            try {
                return Binder.ofParameters(context.request().getParameterMap()).bind("", raw);
            } catch (BindException e) {
                throw new MethodArgumentTypeMismatchException(e.getProperty(), e);
            }
        });
    }

    private static List<String> requestParameter(RequestContext context, String name) throws IOException {
        return context.request().getParameterMap().getOrDefault(name, List.of());
    }

    private static ArgumentResolver allParameters(Type type) {
        boolean multiple = List.class.isAssignableFrom(Types.raw(Types.argument(type, Map.class, 1)));
        return context -> {
            Map<String, List<String>> parameters = context.request().getParameterMap();
            if (multiple) {
                return parameters;
            }
            var first = new LinkedHashMap<String, String>();
            parameters.forEach((name, values) -> first.put(name, values.getFirst()));
            return first;
        };
    }

    private static ArgumentResolver named(Parameter parameter, Type type, String kind, String value, String alias,
            boolean required, String defaultValue, Lookup lookup) {
        String name = name(parameter, value, alias);
        if (!ConversionService.canConvert(type)) {
            throw new IllegalStateException("Cannot convert a " + kind + " to parameter " + parameter + " of "
                    + parameter.getDeclaringExecutable());
        }
        boolean hasDefault = !defaultValue.equals(RequestParam.NO_DEFAULT);
        boolean optional = parameter.getType() == Optional.class;
        boolean primitive = parameter.getType().isPrimitive();
        boolean text = parameter.getType() == String.class || parameter.getType() == Object.class;
        Class<?> raw = parameter.getType();
        boolean collection = raw.isArray() || Iterable.class.isAssignableFrom(raw);
        return context -> {
            List<String> values = lookup.find(context, name);
            if (values.size() == 1 && values.getFirst().isEmpty() && !text && !collection) {
                // An empty form field means that no number, date, or the like was entered
                values = List.of();
            }
            try {
                if (!values.isEmpty()) {
                    return collection && values.size() > 1
                            ? ConversionService.convertAll(values, type)
                            : ConversionService.convert(values.getFirst(), type);
                }
                if (hasDefault) {
                    return ConversionService.convert(defaultValue, type);
                }
            } catch (IllegalArgumentException e) {
                throw new MethodArgumentTypeMismatchException(name, e);
            }
            if (optional) {
                return Optional.empty();
            }
            if (required || primitive) {
                throw new MissingRequestValueException(kind + " '" + name + "'");
            }
            return null;
        };
    }

    private static String name(Parameter parameter, String value, String alias) {
        String declared = value.isEmpty() ? alias : value;
        if (declared.isEmpty() && !parameter.isNamePresent()) {
            throw new IllegalStateException("The names of the parameters of " + parameter.getDeclaringExecutable()
                    + " are missing. Compile with -parameters or name them in the annotations");
        }
        return declared.isEmpty() ? parameter.getName() : declared;
    }

    private static ArgumentResolver attribute(Parameter parameter, RequestAttribute annotation) {
        String name = name(parameter, annotation.value(), annotation.name());
        boolean optional = parameter.getType() == Optional.class;
        boolean required = annotation.required() || parameter.getType().isPrimitive();
        return context -> {
            Object value = context.request().getAttribute(name);
            if (optional) {
                return Optional.ofNullable(value);
            }
            if (value == null && required) {
                throw new MissingRequestValueException("request attribute '" + name + "'");
            }
            return value;
        };
    }

    private static ArgumentResolver body(Type type, Class<?> raw, boolean required, JsonMapper json) {
        return context -> {
            MediaType contentType = context.request().getHeaders().getContentType();
            byte[] body = context.request().getInputStream().readAllBytes();
            if (body.length == 0) {
                if (required) {
                    throw new HttpMessageNotReadableException("Required request body is missing", null);
                }
                return null;
            }
            if (raw == byte[].class) {
                return body;
            }
            if (raw == String.class) {
                return new String(body, contentType == null ? StandardCharsets.UTF_8
                        : contentType.charset(StandardCharsets.UTF_8));
            }
            // Requiring the type also protects against forged cross-site requests, which cannot set it
            if (contentType == null || !contentType.isJson()) {
                throw new HttpMediaTypeNotSupportedException();
            }
            try {
                return json.readValue(body, type);
            } catch (JsonException e) {
                throw new HttpMessageNotReadableException("Cannot read the request body: " + e.getMessage(), e);
            }
        };
    }

    private static ArgumentResolver validating(Parameter parameter, ArgumentResolver resolver) {
        if (!parameter.isAnnotationPresent(Valid.class)) {
            return resolver;
        }
        return context -> {
            Object value = resolver.resolve(context);
            var violations = Validator.validate(value);
            if (!violations.isEmpty()) {
                throw new MethodArgumentNotValidException(violations);
            }
            return value;
        };
    }
}
