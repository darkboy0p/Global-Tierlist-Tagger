package com.gtltagger.tracking;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

/** HTTPS transport with redirects disabled so credentials cannot be forwarded elsewhere. */
public final class JdkHttpTransport implements HttpTransport {
    private final HttpClient client = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(8))
            .followRedirects(HttpClient.Redirect.NEVER)
            .build();

    @Override
    public Response send(String method, String url, String bearer, String modToken, String jsonBody, int timeoutMs) throws IOException {
        URI uri;
        try {
            uri = URI.create(url);
            if (!"https".equalsIgnoreCase(uri.getScheme())
                    || !"globaltierlist-api.vercel.app".equalsIgnoreCase(uri.getHost())
                    || (uri.getPort() != -1 && uri.getPort() != 443)
                    || uri.getUserInfo() != null || uri.getFragment() != null || uri.getQuery() != null
                    || !uri.getPath().startsWith("/api/tracking/")) {
                throw new IOException("Tracking API URL is not an approved GlobalTierlist HTTPS endpoint");
            }
        } catch (IllegalArgumentException e) {
            throw new IOException("Invalid tracking API URL", e);
        }
        HttpRequest.Builder b = HttpRequest.newBuilder(uri)
                .timeout(Duration.ofMillis(timeoutMs))
                .header("Accept", "application/json")
                .header("User-Agent", "GTLTagger-Fabric");
        if (bearer != null && !bearer.isBlank()) b.header("Authorization", "Bearer " + bearer);
        if (modToken != null && !modToken.isBlank()) b.header("X-GTL-Mod-Token", modToken);
        if ("POST".equals(method)) {
            b.header("Content-Type", "application/json");
            b.POST(HttpRequest.BodyPublishers.ofString(jsonBody == null ? "{}" : jsonBody));
        } else {
            b.GET();
        }
        try {
            HttpResponse<String> r = client.send(b.build(), HttpResponse.BodyHandlers.ofString());
            return new Response(r.statusCode(), r.body());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("interrupted", e);
        } catch (RuntimeException e) {
            throw new IOException(e.getMessage(), e);
        }
    }
}
