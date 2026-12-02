package com.ntvdm.iview;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;

/** TypeType's notPipe downloader flow, requesting a combined 360p MP4 for MediaPlayer. */
final class TypeTypeStream {
    private TypeTypeStream() {
    }

    static String resolve(String base, String id) throws IOException, JSONException {
        String watchUrl = "https://www.youtube.com/watch?v=" + id;
        String bootstrap = Http.getString(base + "/api/streams/youtube/sabr/bootstrap?url="
                + URLEncoder.encode(watchUrl, "UTF-8"), 4000, 8000);
        JSONArray streams = new JSONObject(bootstrap).optJSONArray("videoOnlyStreams");
        JSONObject selected = null;
        for (int i = 0; streams != null && i < streams.length(); i++) {
            JSONObject stream = streams.optJSONObject(i);
            if (stream == null || !stream.optString("codec").startsWith("avc")
                    || !stream.optString("resolution").startsWith("360p")
                    || stream.optInt("itag", 0) <= 0) continue;
            selected = stream;
            if (fps(stream) <= 30) break;
        }
        if (selected == null) throw new IOException("TypeType offers no compatible 360p MP4");

        JSONObject options = new JSONObject()
                .put("mode", "video")
                .put("quality", "360")
                .put("format", "mp4")
                .put("videoItag", selected.getString("itag"))
                .put("height", selected.optInt("height", 360))
                .put("fps", fps(selected))
                .put("videoCodec", selected.getString("codec"))
                .put("allowQualityFallback", false)
                .put("sponsorBlock", false)
                .put("thumbnailOnly", false)
                .put("subtitles", new JSONObject().put("enabled", false));
        String job = startJob(base, new JSONObject().put("url", watchUrl).put("options", options));
        return waitForMedia(base, job);
    }

    private static int fps(JSONObject stream) {
        String resolution = stream.optString("resolution");
        int suffix = resolution.indexOf('p') + 1;
        if (suffix > 0 && suffix < resolution.length()) {
            try {
                return Integer.parseInt(resolution.substring(suffix));
            } catch (NumberFormatException ignored) {
                // Fall back to the standard frame rate.
            }
        }
        return 30;
    }

    private static String startJob(String base, JSONObject request) throws IOException, JSONException {
        HttpURLConnection connection = Http.open(base + "/api/downloader/jobs", 4000, 8000);
        try {
            byte[] payload = request.toString().getBytes("UTF-8");
            connection.setInstanceFollowRedirects(false);
            connection.setRequestMethod("POST");
            connection.setDoOutput(true);
            connection.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
            connection.setFixedLengthStreamingMode(payload.length);
            OutputStream output = connection.getOutputStream();
            try {
                output.write(payload);
            } finally {
                output.close();
            }
            InputStream input = connection.getInputStream();
            try {
                ByteArrayOutputStream response = new ByteArrayOutputStream();
                byte[] bytes = new byte[1024];
                int n;
                while ((n = input.read(bytes)) != -1) {
                    if (response.size() + n > 65536) throw new IOException("TypeType response is too large");
                    response.write(bytes, 0, n);
                }
                String job = new JSONObject(response.toString("UTF-8")).getString("id");
                if (!job.matches("[A-Za-z0-9_-]{1,128}")) throw new IOException("Invalid TypeType job ID");
                return job;
            } finally {
                input.close();
            }
        } finally {
            connection.disconnect();
        }
    }

    private static String waitForMedia(String base, String job) throws IOException, JSONException {
        HttpURLConnection connection = Http.open(base + "/api/downloader/jobs/" + job + "/events", 4000, 15000);
        long deadline = android.os.SystemClock.elapsedRealtime() + 45000;
        try {
            connection.setRequestProperty("Accept", "text/event-stream");
            BufferedReader reader = new BufferedReader(new InputStreamReader(connection.getInputStream(), "UTF-8"));
            try {
                while (android.os.SystemClock.elapsedRealtime() < deadline
                        && !Thread.currentThread().isInterrupted()) {
                    String line = reader.readLine();
                    if (line == null) break;
                    if (!line.startsWith("data:") || line.substring(5).trim().length() == 0) continue;
                    JSONObject event = new JSONObject(line.substring(5).trim());
                    String status = event.optString("status");
                    if ("done".equals(status)) {
                        URL artifact = new URL(new URL(base + "/"), event.getString("artifactUrl"));
                        if ("http".equals(artifact.getProtocol()) || "https".equals(artifact.getProtocol())) {
                            return artifact.toString();
                        }
                        throw new IOException("Unsupported TypeType media URL");
                    }
                    if ("error".equals(status) || "failed".equals(status)) {
                        throw new IOException(event.optString("error", "TypeType download failed"));
                    }
                }
            } finally {
                reader.close();
            }
            throw new IOException("TypeType did not return media in time");
        } finally {
            connection.disconnect();
        }
    }
}
