package com.gtltagger.tracking;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Client for the /api/tracking/* endpoints. Blocking; call only from the tracking worker thread. */
public final class TrackingApi {

    public static final String DEFAULT_BASE = "https://globaltierlist-api.vercel.app/api/tracking";
    private static final int TIMEOUT_MS = 15_000;
    // Shared anti-abuse gate; not a confidential credential in a distributed client.
    private static final String MOD_API_TOKEN = "4YT8P3DVXsbtvKPDBXLSQOEK2Wyr42N7L41efdcoirg";

    /** status 0 = network/timeout failure. */
    public static final class ApiException extends Exception {
        private static final long serialVersionUID = 1L;
        public final int status;
        public final String code;

        public ApiException(int status, String code, String message) {
            super(message);
            this.status = status;
            this.code = code;
        }

        public boolean network() {
            return status == 0;
        }
    }

    private final String base;
    private final HttpTransport http;

    public TrackingApi(String base, HttpTransport http) {
        this.base = (base == null || base.isBlank() ? DEFAULT_BASE : base).replaceAll("/+$", "");
        this.http = http;
    }

    private Map<String, Object> call(String method, String path, String bearer, Object body) throws ApiException {
        HttpTransport.Response r;
        try {
            r = http.send(method, base + "/" + path, bearer, MOD_API_TOKEN, body == null ? null : MiniJson.write(body), TIMEOUT_MS);
        } catch (IOException e) {
            throw new ApiException(0, "network", String.valueOf(e.getMessage()));
        }
        Map<String, Object> parsed;
        try {
            parsed = MiniJson.parseObject(r.body() == null || r.body().isBlank() ? "{}" : r.body());
        } catch (RuntimeException e) {
            parsed = new LinkedHashMap<>();
            if (r.status() == 200) {
                throw new ApiException(200, "bad_response", "Server returned invalid JSON");
            }
        }
        if (r.status() != 200) {
            Object code = parsed.get("error");
            Object msg = parsed.get("message");
            throw new ApiException(r.status(), code == null ? "http_" + r.status() : code.toString(), msg == null ? "HTTP " + r.status() : msg.toString());
        }
        return parsed;
    }

    /** Obtain a short-lived signed upload token automatically; no player-side account verification. */
    public Map<String, Object> authIssue(String uuid, String name) throws ApiException {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("uuid", uuid);
        body.put("name", name);
        Map<String, Object> response = call("POST", "auth/issue", null, body);
        if (!(response.get("token") instanceof String)) {
            throw new ApiException(200, "bad_response", "No token");
        }
        return response;
    }

    public Map<String, Object> setConsent(String token, String status, boolean deleteData) throws ApiException {
        Map<String, Object> b = new LinkedHashMap<>();
        b.put("status", status);
        if (deleteData) {
            b.put("delete_data", true);
        }
        return call("POST", "consent", token, b);
    }

    public Map<String, Object> postEvents(String token, List<Map<String, Object>> events, String modVersion) throws ApiException {
        Map<String, Object> b = new LinkedHashMap<>();
        b.put("events", events);
        b.put("mod_version", modVersion);
        return call("POST", "events", token, b);
    }

    public Map<String, Object> status(String token) throws ApiException {
        return call("GET", "status", token, null);
    }
}
