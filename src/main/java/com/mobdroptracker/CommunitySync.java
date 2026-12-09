package com.mobdroptracker;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.mojang.logging.LogUtils;
import org.slf4j.Logger;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Incrementally pushes unsent UUID-tagged kill/drop events to the Cloudflare Workers + D1 API.
 */
public final class CommunitySync {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final Gson GSON = new GsonBuilder().create();
    private static final int MAX_BATCH_SIZE = 100;
    private static final long MAX_BACKOFF_MS = 60_000L;
    private static final long INITIAL_BACKOFF_MS = 5_000L;

    private static final String API_BASE_URL = "https://mob-drop-tracker-api.pandaabear81.workers.dev";
    private static final String INGEST_URL = API_BASE_URL + "/ingest";
    private static final String VERSION_URL = API_BASE_URL + "/version.json";

    private static final HttpClient HTTP = HttpClient.newBuilder()
            .followRedirects(HttpClient.Redirect.NORMAL)
            .connectTimeout(Duration.ofSeconds(15))
            .build();

    private static final ScheduledExecutorService SCHEDULER = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "MobDropTracker-Sync");
        t.setDaemon(true);
        return t;
    });

    private static final AtomicBoolean SCHEDULED = new AtomicBoolean(false);
    private static volatile long lastPushAtMs = 0L;
    private static volatile long nextRetryAtMs = 0L;
    private static volatile int consecutiveFailures = 0;

    private CommunitySync() {
    }

    public static void schedulePush(DropStats stats) {
        if (!BuildIntegrity.isValid() || UpdateChecker.isBlockedByMinVersion() || !stats.hasUnsentEvents()) {
            return;
        }
        if (SCHEDULED.compareAndSet(false, true)) {
            long minInterval = ClientConfig.SYNC_MIN_INTERVAL_MS.get();
            long now = System.currentTimeMillis();
            long earliestAllowed = Math.max(lastPushAtMs + minInterval, nextRetryAtMs);
            long delay = Math.max(0L, earliestAllowed - now);
            SCHEDULER.schedule(() -> runScheduledPush(stats), delay, TimeUnit.MILLISECONDS);
        }
    }

    public static void flushAsync(DropStats stats) {
        if (!BuildIntegrity.isValid() || UpdateChecker.isBlockedByMinVersion() || !stats.hasUnsentEvents()) {
            return;
        }
        SCHEDULER.execute(() -> {
            while (!UpdateChecker.isBlockedByMinVersion() && stats.hasUnsentEvents()) {
                List<DropStats.RawEvent> batch = stats.snapshotUnsentEvents(MAX_BATCH_SIZE);
                if (batch.isEmpty()) {
                    break;
                }
                try {
                    HttpResponse<String> resp = sendEvents(batch);
                    String body = resp.body() == null ? "" : resp.body();
                    if (resp.statusCode() >= 200 && resp.statusCode() < 300 && isAckOk(body)) {
                        consecutiveFailures = 0;
                        nextRetryAtMs = 0L;
                        List<String> ids = batch.stream().map(DropStats.RawEvent::eventId).toList();
                        stats.markEventsSynced(ids);
                    } else {
                        recordFailureBackoff();
                        break;
                    }
                } catch (Exception e) {
                    lastPushAtMs = System.currentTimeMillis();
                    recordFailureBackoff();
                    break;
                }
            }
        });
    }

    public static String pushNowSync(DropStats stats) {
        if (!BuildIntegrity.isValid()) {
            return "Unofficial or tampered build detected. Please download Mob Drop Tracker from CurseForge.";
        }
        if (UpdateChecker.isBlockedByMinVersion()) {
            return "Update required (v" + UpdateChecker.getMinVersion() + "+) on CurseForge before syncing.";
        }
        try {
            List<DropStats.RawEvent> batch = stats.snapshotUnsentEvents(MAX_BATCH_SIZE);
            if (batch.isEmpty()) {
                return "All events are already synced to the community database.";
            }
            HttpResponse<String> resp = sendEvents(batch);
            String body = resp.body() == null ? "" : resp.body();

            if (resp.statusCode() >= 200 && resp.statusCode() < 300 && isAckOk(body)) {
                consecutiveFailures = 0;
                nextRetryAtMs = 0L;
                List<String> ids = batch.stream().map(DropStats.RawEvent::eventId).toList();
                stats.markEventsSynced(ids);
                return "Synced " + batch.size() + " event(s) to community database (" + stats.getUnsentCount() + " remaining).";
            }
            String err = extractError(body);
            if (!err.isEmpty()) {
                return "Community database rejected sync: " + err;
            }
            return "Community database returned HTTP " + resp.statusCode() + ": " + truncate(body, 120);
        } catch (Exception e) {
            return "Community sync failed: " + e.getMessage();
        }
    }

    private static void runScheduledPush(DropStats stats) {
        try {
            List<DropStats.RawEvent> batch = stats.snapshotUnsentEvents(MAX_BATCH_SIZE);
            if (batch.isEmpty()) {
                return;
            }
            HttpResponse<String> resp = sendEvents(batch);
            String body = resp.body() == null ? "" : resp.body();
            if (resp.statusCode() >= 200 && resp.statusCode() < 300 && isAckOk(body)) {
                consecutiveFailures = 0;
                nextRetryAtMs = 0L;
                List<String> ids = batch.stream().map(DropStats.RawEvent::eventId).toList();
                stats.markEventsSynced(ids);
            } else {
                recordFailureBackoff();
                String err = extractError(body);
                LOGGER.warn("Community database rejected/failed sync (HTTP {}): {}",
                        resp.statusCode(), err.isEmpty() ? truncate(body, 160) : err);
            }
        } catch (Exception e) {
            lastPushAtMs = System.currentTimeMillis();
            recordFailureBackoff();
            LOGGER.warn("Failed to sync incremental events to community database: {}", e.getMessage());
        } finally {
            SCHEDULED.set(false);
            if (stats.hasUnsentEvents()) {
                schedulePush(stats);
            }
        }
    }

    private static void recordFailureBackoff() {
        int failures = Math.min(consecutiveFailures, 4);
        long backoffMs = Math.min(MAX_BACKOFF_MS, INITIAL_BACKOFF_MS << failures);
        consecutiveFailures = Math.min(consecutiveFailures + 1, 10);
        nextRetryAtMs = System.currentTimeMillis() + backoffMs;
    }

    private static HttpResponse<String> sendEvents(List<DropStats.RawEvent> events) throws Exception {
        Map<String, Object> payload = new LinkedHashMap<>();
        String modVersion = UpdateChecker.getCurrentModVersion();
        if (!modVersion.isEmpty()) {
            payload.put("modVersion", modVersion);
        }
        payload.put("events", events);
        String json = GSON.toJson(payload);

        HttpRequest req = HttpRequest.newBuilder()
                .uri(URI.create(INGEST_URL))
                .timeout(Duration.ofSeconds(35))
                .header("Content-Type", "application/json; charset=UTF-8")
                .header("User-Agent", "MobDropTracker/" + (modVersion.isEmpty() ? "unknown" : modVersion))
                .header("X-MDT-Build", modVersion.isEmpty() ? "unknown" : modVersion)
                .POST(HttpRequest.BodyPublishers.ofString(json, StandardCharsets.UTF_8))
                .build();
        HttpResponse<String> resp = HTTP.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        lastPushAtMs = System.currentTimeMillis();
        return resp;
    }

    private static boolean isAckOk(String body) {
        String normalized = body.replaceAll("\\s+", "");
        return normalized.contains("\"ok\":true");
    }

    private static String extractError(String body) {
        try {
            @SuppressWarnings("unchecked")
            Map<String, Object> parsed = GSON.fromJson(body, Map.class);
            if (parsed != null && parsed.get("error") != null) {
                return String.valueOf(parsed.get("error"));
            }
        } catch (Exception ignored) {
        }
        return "";
    }

    private static String truncate(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max) + "...";
    }

    static String getVersionUrl() {
        return VERSION_URL;
    }
}
