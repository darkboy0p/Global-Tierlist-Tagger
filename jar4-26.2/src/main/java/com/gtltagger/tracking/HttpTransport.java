package com.gtltagger.tracking;

import java.io.IOException;

/** Blocking HTTP abstraction; only used by the tracking worker thread. */
public interface HttpTransport {
    record Response(int status, String body) {}
    Response send(String method, String url, String bearer, String modToken, String jsonBody, int timeoutMs) throws IOException;
}
