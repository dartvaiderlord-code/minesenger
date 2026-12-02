package io.minesenger;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;

final class ChatApi {
    private final String base;
    private final String token;

    ChatApi(String base, String token) {
        URI uri = URI.create(base);
        String host = uri.getHost();
        String scheme = uri.getScheme();
        if (host == null || uri.getUserInfo() != null || uri.getQuery() != null
                || uri.getFragment() != null || uri.getPort() == 0 || uri.getPort() > 65535
                || !(uri.getPath().isEmpty() || "/".equals(uri.getPath()))
                || !("https".equals(scheme) || ("http".equals(scheme) && privateIp(host)))) {
            throw new IllegalArgumentException();
        }
        if (!token.matches("[A-Za-z0-9_-]{32,128}")) {
            throw new IllegalArgumentException();
        }
        this.base = base.endsWith("/") ? base.substring(0, base.length() - 1) : base;
        this.token = token;
    }

    private static boolean privateIp(String host) {
        if (!host.matches("(0|[1-9][0-9]{0,2})(\\.(0|[1-9][0-9]{0,2})){3}")) {
            return false;
        }
        String[] parts = host.split("\\.");
        for (String part : parts) {
            if (Integer.parseInt(part) > 255) {
                return false;
            }
        }
        int first = Integer.parseInt(parts[0]);
        int second = Integer.parseInt(parts[1]);
        return first == 10 || first == 127 || (first == 192 && second == 168)
                || (first == 172 && second >= 16 && second <= 31);
    }

    JSONObject poll(String epoch, long cursor) throws Exception {
        if (!epoch.matches("([a-f0-9]{32})?")) {
            throw new IOException("Invalid epoch");
        }
        return request("/v1/messages?epoch=" + epoch + "&after=" + cursor, null);
    }

    void send(String name, String text) throws Exception {
        request("/v1/messages", new JSONObject().put("name", name).put("text", text));
    }

    private JSONObject request(String path, JSONObject payload) throws Exception {
        HttpURLConnection connection = (HttpURLConnection) new URL(base + path).openConnection();
        connection.setInstanceFollowRedirects(false);
        connection.setConnectTimeout(5000);
        connection.setReadTimeout(8000);
        connection.setRequestProperty("Authorization", "Bearer " + token);
        try {
            if (payload != null) {
                byte[] bytes = payload.toString().getBytes(StandardCharsets.UTF_8);
                connection.setRequestMethod("POST");
                connection.setDoOutput(true);
                connection.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                connection.setFixedLengthStreamingMode(bytes.length);
                try (OutputStream output = connection.getOutputStream()) {
                    output.write(bytes);
                }
            }
            int status = connection.getResponseCode();
            if (status != (payload == null ? 200 : 201)) {
                throw new HttpError(status);
            }
            try (InputStream input = connection.getInputStream();
                 ByteArrayOutputStream result = new ByteArrayOutputStream()) {
                byte[] buffer = new byte[4096];
                for (int read; (read = input.read(buffer)) != -1;) {
                    if (result.size() + read > 1024 * 1024) {
                        throw new IOException("Response too large");
                    }
                    result.write(buffer, 0, read);
                }
                return new JSONObject(result.toString("UTF-8"));
            }
        } finally {
            connection.disconnect();
        }
    }

    static final class HttpError extends IOException {
        final int status;

        HttpError(int status) {
            this.status = status;
        }
    }
}
