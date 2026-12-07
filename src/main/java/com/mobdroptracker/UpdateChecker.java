package com.mobdroptracker;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.mojang.logging.LogUtils;
import net.minecraft.ChatFormatting;
import net.minecraft.SharedConstants;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.Style;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.ModList;
import net.neoforged.fml.VersionChecker;
import net.neoforged.neoforgespi.language.IModInfo;
import org.slf4j.Logger;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Checks for mod updates via the Google Apps Script update endpoint (backed by CurseForge)
 * and NeoForge's VersionChecker, notifying the player in chat and enforcing minVersion cutoffs.
 */
public final class UpdateChecker {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final Gson GSON = new GsonBuilder().create();
    private static final long CHECK_COOLDOWN_MS = 15 * 60 * 1000L;
    private static final int LOGIN_NOTIFY_DELAY_TICKS = 40;

    public static final String CURSEFORGE_URL = "https://www.curseforge.com/minecraft/mc-addons/mob-drop-tracker";

    private static final HttpClient HTTP = HttpClient.newBuilder()
            .followRedirects(HttpClient.Redirect.NORMAL)
            .connectTimeout(Duration.ofSeconds(15))
            .build();

    private static final AtomicBoolean CHECK_IN_PROGRESS = new AtomicBoolean(false);
    private static volatile long lastCheckAtMs = 0L;
    private static volatile boolean checkCompleted = false;

    private static volatile String latestVersion = "";
    private static volatile String minVersion = "";
    private static volatile String downloadUrl = CURSEFORGE_URL;
    private static volatile boolean updateAvailable = false;
    private static volatile boolean blockedByMinVersion = false;

    private static volatile boolean notifiedThisSession = false;
    private static volatile int ticksSinceLogin = 0;

    private UpdateChecker() {
    }

    /**
     * Returns this mod's version from neoforge.mods.toml, or empty string if unavailable.
     */
    public static String getCurrentModVersion() {
        Optional<? extends ModContainer> container = ModList.get().getModContainerById(MobDropTrackerMod.MODID);
        if (container.isPresent()) {
            return container.get().getModInfo().getVersion().toString();
        }
        return "";
    }

    public static boolean isUpdateAvailable() {
        return updateAvailable;
    }

    public static boolean isBlockedByMinVersion() {
        return blockedByMinVersion;
    }

    public static String getLatestVersion() {
        return latestVersion;
    }

    public static String getMinVersion() {
        return minVersion;
    }

    public static String getDownloadUrl() {
        return downloadUrl;
    }

    public static void onLoggedIn() {
        notifiedThisSession = false;
        ticksSinceLogin = 0;
        startAsyncCheck();
    }

    public static void tickClient(Minecraft mc) {
        if (mc.player == null || mc.level == null || notifiedThisSession) {
            return;
        }
        if (ticksSinceLogin < LOGIN_NOTIFY_DELAY_TICKS) {
            ticksSinceLogin++;
            return;
        }
        if (!checkCompleted) {
            return;
        }
        notifiedThisSession = true;
        sendLoginChatNotification(mc.player);
    }

    /**
     * Triggers an asynchronous update check if the cooldown has elapsed.
     */
    public static void startAsyncCheck() {
        long now = System.currentTimeMillis();
        if (checkCompleted && (now - lastCheckAtMs < CHECK_COOLDOWN_MS)) {
            return;
        }
        if (!CHECK_IN_PROGRESS.compareAndSet(false, true)) {
            return;
        }
        Thread t = new Thread(UpdateChecker::runCheck, "MobDropTracker-UpdateCheck");
        t.setDaemon(true);
        t.start();
    }

    private static void runCheck() {
        try {
            String current = getCurrentModVersion();
            if (!isComparableVersion(current)) {
                checkCompleted = true;
                lastCheckAtMs = System.currentTimeMillis();
                return;
            }

            boolean parsedEndpoint = fetchEndpointUpdateInfo(current);
            if (!parsedEndpoint) {
                applyNeoForgeVersionCheckerFallback(current);
            }
            lastCheckAtMs = System.currentTimeMillis();
            checkCompleted = true;
        } catch (Exception e) {
            LOGGER.debug("Update check failed: {}", e.getMessage());
            applyNeoForgeVersionCheckerFallback(getCurrentModVersion());
            lastCheckAtMs = System.currentTimeMillis();
            checkCompleted = true;
        } finally {
            CHECK_IN_PROGRESS.set(false);
        }
    }

    private static boolean fetchEndpointUpdateInfo(String current) {
        String url = GoogleSheetsSync.getWebhookUrl();
        if (url.isEmpty()) {
            return false;
        }
        try {
            HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create(url))
                    .timeout(Duration.ofSeconds(15))
                    .GET()
                    .build();
            HttpResponse<String> resp = HTTP.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            String body = resp.body() == null ? "" : resp.body().trim();
            if (resp.statusCode() < 200 || resp.statusCode() >= 300 || body.isEmpty()
                    || body.startsWith("<") || !body.startsWith("{")) {
                return false;
            }

            @SuppressWarnings("unchecked")
            Map<String, Object> root = GSON.fromJson(body, Map.class);
            if (root == null) {
                return false;
            }

            String resolvedUrl = pickSafeCurseForgeUrl(
                    asNonBlankString(root.get("fileUrl")),
                    asNonBlankString(root.get("homepage"))
            );
            String resolvedMin = asNonBlankString(root.get("minVersion"));
            String resolvedLatest = extractLatestFromPromos(root.get("promos"));
            if (resolvedLatest.isEmpty()) {
                resolvedLatest = asNonBlankString(root.get("latestVersion"));
            }

            downloadUrl = resolvedUrl;
            minVersion = resolvedMin;
            latestVersion = resolvedLatest;
            blockedByMinVersion = isComparableVersion(resolvedMin) && compareVersions(current, resolvedMin) < 0;
            updateAvailable = isComparableVersion(resolvedLatest) && compareVersions(current, resolvedLatest) < 0;
            return true;
        } catch (Exception e) {
            LOGGER.debug("Update endpoint fetch failed: {}", e.getMessage());
            return false;
        }
    }

    private static void applyNeoForgeVersionCheckerFallback(String current) {
        if (!isComparableVersion(current)) {
            return;
        }
        Optional<? extends ModContainer> container = ModList.get().getModContainerById(MobDropTrackerMod.MODID);
        if (container.isEmpty()) {
            return;
        }
        IModInfo info = container.get().getModInfo();
        VersionChecker.CheckResult result = VersionChecker.getResult(info);
        if (result == null) {
            return;
        }
        VersionChecker.Status status = result.status();
        if (status == VersionChecker.Status.OUTDATED || status == VersionChecker.Status.BETA_OUTDATED) {
            if (result.target() != null) {
                String target = result.target().toString();
                if (isComparableVersion(target) && compareVersions(current, target) < 0) {
                    latestVersion = target;
                    updateAvailable = true;
                }
            }
            if (result.url() != null && !result.url().isBlank()) {
                downloadUrl = pickSafeCurseForgeUrl(result.url(), CURSEFORGE_URL);
            }
        }
    }

    private static String extractLatestFromPromos(Object promosObj) {
        if (!(promosObj instanceof Map<?, ?> promos)) {
            return "";
        }
        String mcVersion = SharedConstants.getCurrentVersion().name();
        String latest = asNonBlankString(promos.get(mcVersion + "-latest"));
        if (!latest.isEmpty()) {
            return latest;
        }
        return asNonBlankString(promos.get(mcVersion + "-recommended"));
    }

    private static String pickSafeCurseForgeUrl(String primary, String secondary) {
        if (isAllowedCurseForgeUrl(primary)) {
            return primary;
        }
        if (isAllowedCurseForgeUrl(secondary)) {
            return secondary;
        }
        return CURSEFORGE_URL;
    }

    private static boolean isAllowedCurseForgeUrl(String url) {
        return url != null && url.startsWith("https://www.curseforge.com/");
    }

    private static String asNonBlankString(Object obj) {
        if (obj == null) {
            return "";
        }
        String s = String.valueOf(obj).trim();
        return s.isEmpty() || "null".equalsIgnoreCase(s) ? "" : s;
    }

    private static void sendLoginChatNotification(LocalPlayer player) {
        String current = getCurrentModVersion();
        if (blockedByMinVersion) {
            Component link = buildClickableCurseForgeLink(downloadUrl, "Download update on CurseForge");
            Component msg = Component.literal("[Mob Drop Tracker] ")
                    .withStyle(ChatFormatting.RED, ChatFormatting.BOLD)
                    .append(Component.literal("Version v" + current + " is outdated (minimum required: v" + minVersion
                            + "). Drops will NOT be recorded or synced until you update: ")
                            .withStyle(ChatFormatting.RED))
                    .append(link);
            player.sendSystemMessage(msg);
            return;
        }
        if (updateAvailable) {
            Component link = buildClickableCurseForgeLink(downloadUrl, "Download v" + latestVersion + " on CurseForge");
            Component msg = Component.literal("[Mob Drop Tracker] ")
                    .withStyle(ChatFormatting.GOLD)
                    .append(Component.literal("Update available (v" + current + " -> v" + latestVersion + "): ")
                            .withStyle(ChatFormatting.YELLOW))
                    .append(link);
            player.sendSystemMessage(msg);
        }
    }

    private static Component buildClickableCurseForgeLink(String url, String label) {
        URI uri;
        try {
            uri = URI.create(url);
        } catch (IllegalArgumentException e) {
            uri = URI.create(CURSEFORGE_URL);
        }
        Style linkStyle = Style.EMPTY
                .withColor(ChatFormatting.AQUA)
                .withUnderlined(true)
                .withClickEvent(new ClickEvent.OpenUrl(uri))
                .withHoverEvent(new HoverEvent.ShowText(Component.literal("Open CurseForge page in your browser")));
        return Component.literal("[" + label + "]").withStyle(linkStyle);
    }

    static boolean isComparableVersion(String version) {
        return version != null && !version.isBlank() && Character.isDigit(version.trim().charAt(0));
    }

    static int compareVersions(String a, String b) {
        List<Integer> pa = parseNumericParts(a);
        List<Integer> pb = parseNumericParts(b);
        int max = Math.max(pa.size(), pb.size());
        for (int i = 0; i < max; i++) {
            int va = i < pa.size() ? pa.get(i) : 0;
            int vb = i < pb.size() ? pb.get(i) : 0;
            if (va != vb) {
                return Integer.compare(va, vb);
            }
        }
        return 0;
    }

    private static List<Integer> parseNumericParts(String version) {
        List<Integer> parts = new ArrayList<>();
        if (version == null) {
            return parts;
        }
        String[] tokens = version.trim().split("[^0-9]+");
        for (String token : tokens) {
            if (!token.isEmpty()) {
                try {
                    parts.add(Integer.parseInt(token));
                } catch (NumberFormatException ignored) {
                }
            }
        }
        return parts;
    }
}
