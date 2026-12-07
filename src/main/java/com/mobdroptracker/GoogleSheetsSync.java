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
 * Incrementally pushes unsent UUID-tagged kill/drop events to Google Apps Script,
 * with shared secret authentication, formula-injection sanitization, and server-side deduplication.
 */
public final class GoogleSheetsSync {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final Gson GSON = new GsonBuilder().create();
    private static final int MAX_BATCH_SIZE = 100;
    private static final long MAX_BACKOFF_MS = 60_000L;
    private static final long INITIAL_BACKOFF_MS = 5_000L;

    private static final HttpClient HTTP = HttpClient.newBuilder()
            .followRedirects(HttpClient.Redirect.NORMAL)
            .connectTimeout(Duration.ofSeconds(15))
            .build();

    private static final ScheduledExecutorService SCHEDULER = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "MobDropTracker-GoogleSheets");
        t.setDaemon(true);
        return t;
    });

    private static final AtomicBoolean SCHEDULED = new AtomicBoolean(false);
    private static volatile long lastPushAtMs = 0L;
    private static volatile long nextRetryAtMs = 0L;
    private static volatile int consecutiveFailures = 0;

    private static final String DEFAULT_WEBHOOK_URL = "https://script.google.com/macros/s/AKfycbxLA3CZ1oHG3cIzPJXU5AaVu7b07UJLzJmh_NdSxr2llvIZfbvCMNyQN6QxtPbORVyn/exec";

    private GoogleSheetsSync() {
    }

    public static void schedulePush(DropStats stats) {
        if (UpdateChecker.isBlockedByMinVersion()) {
            return;
        }
        String url = getWebhookUrl();
        if (url.isEmpty() || !stats.hasUnsentEvents()) {
            return;
        }
        if (SCHEDULED.compareAndSet(false, true)) {
            long minInterval = ClientConfig.GOOGLE_SHEET_MIN_INTERVAL_MS.get();
            long now = System.currentTimeMillis();
            long earliestAllowed = Math.max(lastPushAtMs + minInterval, nextRetryAtMs);
            long delay = Math.max(0L, earliestAllowed - now);
            SCHEDULER.schedule(() -> runScheduledPush(stats), delay, TimeUnit.MILLISECONDS);
        }
    }

    public static String pushNowSync(DropStats stats) {
        if (UpdateChecker.isBlockedByMinVersion()) {
            return "Update required (v" + UpdateChecker.getMinVersion() + "+) on CurseForge before syncing.";
        }
        String url = getWebhookUrl();
        if (url.isEmpty()) {
            return "No Google Sheet Web App URL configured.";
        }
        try {
            List<DropStats.RawEvent> batch = stats.snapshotUnsentEvents(MAX_BATCH_SIZE);
            boolean rebuild = batch.isEmpty();
            HttpResponse<String> resp = sendEvents(url, batch, rebuild);
            String body = resp.body() == null ? "" : resp.body();

            if (resp.statusCode() >= 200 && resp.statusCode() < 300 && isAckOk(body)) {
                consecutiveFailures = 0;
                nextRetryAtMs = 0L;
                if (!batch.isEmpty()) {
                    List<String> ids = batch.stream().map(DropStats.RawEvent::eventId).toList();
                    stats.markEventsSynced(ids);
                    DropExporter.saveStateOnly(stats);
                }
                return "Synced " + batch.size() + " event(s) live to Google Sheets (" + stats.getUnsentCount() + " remaining).";
            }
            if (body.contains("<html") || body.contains("<!DOCTYPE")) {
                if (body.contains("Lock timeout")) {
                    return "Google Sheets is busy (Apps Script lock timeout). Try again in a few seconds.";
                }
                return "Google returned a login/HTML page instead of JSON. In Apps Script Deploy settings, set 'Who has access' to 'Anyone'.";
            }
            String err = extractError(body);
            if (!err.isEmpty()) {
                return "Google Sheets rejected sync: " + err;
            }
            return "Google Sheets returned HTTP " + resp.statusCode() + ": " + truncate(body, 120);
        } catch (Exception e) {
            return "Google Sheets sync failed: " + e.getMessage();
        }
    }

    private static void runScheduledPush(DropStats stats) {
        try {
            String url = getWebhookUrl();
            if (url.isEmpty()) {
                return;
            }
            List<DropStats.RawEvent> batch = stats.snapshotUnsentEvents(MAX_BATCH_SIZE);
            if (batch.isEmpty()) {
                return;
            }
            HttpResponse<String> resp = sendEvents(url, batch, false);
            String body = resp.body() == null ? "" : resp.body();
            if (resp.statusCode() >= 200 && resp.statusCode() < 300 && isAckOk(body)) {
                consecutiveFailures = 0;
                nextRetryAtMs = 0L;
                List<String> ids = batch.stream().map(DropStats.RawEvent::eventId).toList();
                stats.markEventsSynced(ids);
                DropExporter.saveStateOnly(stats);
            } else {
                recordFailureBackoff();
                String err = extractError(body);
                if (err.isEmpty() && (body.contains("<html") || body.contains("<!DOCTYPE"))) {
                    err = body.contains("Lock timeout")
                            ? "Apps Script lock timeout (busy)"
                            : "HTML error/login page returned";
                }
                LOGGER.warn("Google Sheets rejected/failed sync (HTTP {}): {}",
                        resp.statusCode(), err.isEmpty() ? truncate(body, 160) : err);
            }
        } catch (Exception e) {
            lastPushAtMs = System.currentTimeMillis();
            recordFailureBackoff();
            LOGGER.warn("Failed to sync incremental events to Google Sheets: {}", e.getMessage());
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

    private static HttpResponse<String> sendEvents(String url, List<DropStats.RawEvent> events, boolean rebuild) throws Exception {
        Map<String, Object> payload = new LinkedHashMap<>();
        String secret = getSecret();
        if (!secret.isEmpty()) {
            payload.put("secret", secret);
        }
        String modVersion = UpdateChecker.getCurrentModVersion();
        if (!modVersion.isEmpty()) {
            payload.put("modVersion", modVersion);
        }
        payload.put("rebuild", rebuild);
        payload.put("events", events);
        String json = GSON.toJson(payload);

        HttpRequest req = HttpRequest.newBuilder()
                .uri(URI.create(url))
                .timeout(Duration.ofSeconds(35))
                .header("Content-Type", "application/json; charset=UTF-8")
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

    static String getWebhookUrl() {
        return DEFAULT_WEBHOOK_URL;
    }

    private static String getSecret() {
        String raw = ClientConfig.GOOGLE_SHEET_SECRET.get();
        return raw == null ? "" : raw.trim();
    }
}
