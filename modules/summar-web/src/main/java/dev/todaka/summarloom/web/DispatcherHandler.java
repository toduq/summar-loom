package dev.todaka.summarloom.web;

import dev.todaka.summarloom.context.Annotations;
import dev.todaka.summarloom.http.HttpHeaders;
import dev.todaka.summarloom.http.HttpMethod;
import dev.todaka.summarloom.http.HttpProtocolException;
import dev.todaka.summarloom.http.HttpStatus;
import dev.todaka.summarloom.http.HttpStatusCode;
import dev.todaka.summarloom.http.MediaType;
import dev.todaka.summarloom.http.server.ClientDisconnectedException;
import dev.todaka.summarloom.http.server.HttpHandler;
import dev.todaka.summarloom.http.server.HttpServerRequest;
import dev.todaka.summarloom.http.server.HttpServerResponse;
import dev.todaka.summarloom.json.JsonMapper;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Passes requests through the filters and interceptors to the matching controller method. */
final class DispatcherHandler implements HttpHandler {

    private static final System.Logger LOG = System.getLogger(DispatcherHandler.class.getName());

    /** The request attribute with the headers that were set before the controller method was called. */
    private static final String INITIAL_HEADERS = DispatcherHandler.class.getName() + ".initialHeaders";

    private final ControllerMappings mappings;
    private final InterceptorRegistry interceptors;
    private final ResponseWriter writer;
    private final JsonMapper json;
    private final RequestSession.Settings sessions;
    private final boolean includeMessage;
    private final FilterChain chain;

    DispatcherHandler(ControllerMappings mappings, List<Filter> filters, InterceptorRegistry interceptors,
            JsonMapper json, RequestSession.Settings sessions, boolean includeMessage) {
        this.mappings = mappings;
        this.interceptors = interceptors;
        this.writer = new ResponseWriter(json);
        this.json = json;
        this.sessions = sessions;
        this.includeMessage = includeMessage;
        FilterChain next = this::dispatch;
        for (Filter filter : filters.reversed()) {
            FilterChain rest = next;
            next = (request, response) -> filter.doFilter(request, response, rest);
        }
        this.chain = next;
    }

    @Override
    public void handle(HttpServerRequest request, HttpServerResponse response) throws Exception {
        new RequestSession(sessions, request, response);
        try {
            chain.doFilter(request, response);
        } catch (Exception e) {
            // Thrown by a filter, or by a controller that had already started the response
            writeError(e, request, response);
        }
    }

    private void dispatch(HttpServerRequest request, HttpServerResponse response) throws Exception {
        HandlerMethod controller = null;
        try {
            List<String> path = request.getRequestURI().equals("*")
                    ? List.of("*") : PathPattern.split(request.getRequestURI());
            RouteTable.Match match;
            try {
                match = mappings.routes().match(request.getMethod(), path, contentType(request),
                        ResponseWriter.accepted(request));
            } catch (HttpRequestMethodNotSupportedException e) {
                if (request.getMethod() == HttpMethod.OPTIONS) {
                    response.getHeaders().putAll(e.getHeaders());
                    return;
                }
                throw e;
            }
            controller = match.route().handler().toHandlerMethod();
            call(match, controller, interceptors.matching(path), request, response);
        } catch (ClientDisconnectedException e) {
            throw e;
        } catch (HttpProtocolException e) {
            handleException(new InvalidRequestException(e), controller, request, response);
        } catch (Exception e) {
            handleException(e, controller, request, response);
        }
    }

    private static MediaType contentType(HttpServerRequest request) {
        try {
            return request.getHeaders().getContentType();
        } catch (IllegalArgumentException _) {
            throw new HttpMediaTypeNotSupportedException();
        }
    }

    private void call(RouteTable.Match match, HandlerMethod controller, List<HandlerInterceptor> matching,
            HttpServerRequest request, HttpServerResponse response) throws Exception {
        var entered = new ArrayList<HandlerInterceptor>();
        Exception failure = null;
        try {
            for (HandlerInterceptor interceptor : matching) {
                if (!interceptor.preHandle(request, response, controller)) {
                    return;
                }
                entered.add(interceptor);
            }
            request.setAttribute(INITIAL_HEADERS, copy(response.getHeaders()));
            var context = new RequestContext(request, response, match.variables(), null);
            Object result = match.route().handler().invoke(context);
            writer.write(result, controller.method(), match.route().produces(), request, response);
            for (HandlerInterceptor interceptor : entered.reversed()) {
                interceptor.postHandle(request, response, controller);
            }
        } catch (Exception e) {
            failure = e;
            throw e;
        } finally {
            for (HandlerInterceptor interceptor : entered.reversed()) {
                try {
                    interceptor.afterCompletion(request, response, controller, failure);
                } catch (Exception e) {
                    LOG.log(System.Logger.Level.ERROR, "Interceptor failed after completion", e);
                }
            }
        }
    }

    private void handleException(Exception exception, HandlerMethod controller, HttpServerRequest request,
            HttpServerResponse response) throws Exception {
        if (response.isCommitted()) {
            throw exception;
        }
        var match = mappings.findExceptionHandler(controller, exception);
        if (match == null) {
            writeError(exception, request, response);
            return;
        }
        discard(request, response);
        try {
            Object result = match.handler()
                    .invoke(new RequestContext(request, response, Map.of(), match.exception()));
            writer.write(result, match.handler().method(), List.of(), request, response);
        } catch (ClientDisconnectedException e) {
            throw e;
        } catch (Exception e) {
            if (e != exception) {
                e.addSuppressed(exception);
            }
            writeError(e, request, response);
        }
    }

    /**
     * Discards the response of the failed attempt. Headers set by filters and interceptors are kept,
     * because those for security or CORS matter for errors, too.
     */
    private static void discard(HttpServerRequest request, HttpServerResponse response) {
        var headers = (HttpHeaders) request.getAttribute(INITIAL_HEADERS);
        if (headers == null) {
            headers = copy(response.getHeaders());
            // If the exception handler fails, its headers are discarded as well
            request.setAttribute(INITIAL_HEADERS, headers);
        }
        // These describe the discarded body
        headers.remove(HttpHeaders.CONTENT_TYPE);
        headers.remove(HttpHeaders.CONTENT_LENGTH);
        headers.remove("Content-Encoding");
        response.reset();
        response.getHeaders().putAll(headers);
        // The session exists, even if the controller that created it has failed
        RequestSession.of(request).writeCookie();
    }

    private static HttpHeaders copy(HttpHeaders headers) {
        var copy = new HttpHeaders();
        copy.putAll(headers);
        return copy;
    }

    /** Responds with the same JSON as the error page of Spring Boot. */
    private void writeError(Exception exception, HttpServerRequest request, HttpServerResponse response)
            throws Exception {
        if (response.isCommitted() || exception instanceof ClientDisconnectedException) {
            throw exception;
        }
        var headers = new HttpHeaders();
        HttpStatusCode status = switch (exception) {
            case RequestException e -> {
                headers = e.getHeaders();
                yield e.getStatusCode();
            }
            case ResponseStatusException e -> e.getStatusCode();
            case HttpProtocolException e -> e.getStatus();
            default -> {
                var annotation = Annotations.find(exception.getClass(), ResponseStatus.class);
                yield annotation == null ? HttpStatus.INTERNAL_SERVER_ERROR : annotation.value();
            }
        };
        if (status.is5xxServerError()) {
            LOG.log(System.Logger.Level.ERROR, "Request " + request.getMethod() + " " + request.getRequestURI()
                    + " failed", exception);
        } else {
            LOG.log(System.Logger.Level.DEBUG, "Request rejected", exception);
        }

        var body = new LinkedHashMap<String, Object>();
        body.put("timestamp", Instant.now().truncatedTo(ChronoUnit.MILLIS));
        body.put("status", status.value());
        body.put("error", status instanceof HttpStatus known ? known.getReasonPhrase() : "Http Status " + status.value());
        if (includeMessage && exception.getMessage() != null) {
            body.put("message", exception.getMessage());
        }
        body.put("path", request.getRequestURI());
        discard(request, response);
        response.setStatus(status);
        response.getHeaders().putAll(headers);
        response.getHeaders().setContentType(MediaType.APPLICATION_JSON);
        response.getOutputStream().write(json.writeValueAsBytes(body));
    }
}
