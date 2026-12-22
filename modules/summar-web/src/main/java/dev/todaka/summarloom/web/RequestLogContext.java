package dev.todaka.summarloom.web;

import dev.todaka.summarloom.http.server.HttpServerRequest;
import dev.todaka.summarloom.logging.MDC;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Identifies the request in everything that is logged while it is processed. */
final class RequestLogContext {

    /** Strict, because the value comes from the client and ends up in every message. */
    private static final Pattern REQUEST_ID = Pattern.compile("[A-Za-z0-9._:/+=-]{1,128}");

    /** The format of W3C Trace Context. Later versions may append further fields. */
    private static final Pattern TRACE_PARENT = Pattern.compile(
            "(?!ff)[0-9a-f]{2}-(?!0{32})([0-9a-f]{32})-(?!0{16})[0-9a-f]{16}-[0-9a-f]{2}(-.*)?");

    private RequestLogContext() {}

    static void fill(HttpServerRequest request) {
        String requestId = request.getHeader("X-Request-Id");
        MDC.put("requestId", requestId != null && REQUEST_ID.matcher(requestId).matches()
                ? requestId : UUID.randomUUID().toString());
        MDC.put("requestStartTime", Instant.now().truncatedTo(ChronoUnit.MILLIS).toString());
        String traceParent = request.getHeader("traceparent");
        if (traceParent != null) {
            Matcher matcher = TRACE_PARENT.matcher(traceParent);
            if (matcher.matches()) {
                MDC.put("traceId", matcher.group(1));
            }
        }
    }
}
