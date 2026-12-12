package com.careerpilot.common.trace;

import org.slf4j.MDC;

/** The id that links an error response to its log lines. */
public final class TraceId {

    static final String MDC_KEY = "traceId";

    private TraceId() {
    }

    /** The id of the current request, or null outside a request. */
    public static String current() {
        return MDC.get(MDC_KEY);
    }
}
