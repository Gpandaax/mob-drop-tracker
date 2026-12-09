package com.mobdroptracker;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Thread-safe compiled statistics store grouped by Floor and Mob, plus incremental unsent event queue.
 */
public final class DropStats {
    private static final DateTimeFormatter TS_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final int MAX_SYNCED_ID_CACHE = 5000;

    public record ItemInfo(String itemId, String displayName, String rarity, String stackOrDurability, String statsText) {
    }

    public record ItemDropSnapshot(String itemName, String itemId, String rarity, String stackOrDurability,
                                   String statsText, int totalQuantity, int dropEvents) {
    }

    public record MobSnapshot(int floorNumber, String floorName, String mobName, String mobId,
                              int kills, List<ItemDropSnapshot> drops) {
    }

    public record RawEvent(String eventId, String timestamp, String playerName, String eventType,
                           int floorNumber, String floorName, String mobName, String mobId,
                           boolean elite,
                           String itemName, String itemId, int quantity, String source,
                           String rarity, String stackOrDurability, String statsText) {
    }

    public record StatsSnapshot(String sessionStartedAt, String lastUpdatedAt,
                                int totalKills, int totalDropItems,
                                List<MobSnapshot> mobs,
                                List<RawEvent> unsentEvents,
                                List<String> syncedEventIds,
                                List<String> seenMobKeys) {
    }

    private static final class ItemDropEntry {
        final String itemName;
        final String itemId;
        String rarity;
        String stackOrDurability;
        String statsText;
        int totalQuantity;
        int dropEvents;

        ItemDropEntry(String itemName, String itemId, String rarity, String stackOrDurability, String statsText) {
            this.itemName = itemName;
            this.itemId = itemId;
            this.rarity = rarity;
            this.stackOrDurability = stackOrDurability;
            this.statsText = statsText;
        }
    }

    private static final class MobEntry {
        final int floorNumber;
        final String floorName;
        final String mobName;
        final String mobId;
        int kills;
        final Map<String, ItemDropEntry> drops = new LinkedHashMap<>();

        MobEntry(int floorNumber, String floorName, String mobName, String mobId) {
            this.floorNumber = floorNumber;
            this.floorName = floorName;
            this.mobName = mobName;
            this.mobId = mobId;
        }

        void addDrop(ItemInfo info, int quantity) {
            String itemKey = info.displayName() + "|" + info.itemId() + "|" + info.statsText();
            ItemDropEntry entry = drops.computeIfAbsent(itemKey,
                    k -> new ItemDropEntry(info.displayName(), info.itemId(),
                            info.rarity(), info.stackOrDurability(), info.statsText()));
            if ((entry.statsText == null || entry.statsText.isBlank()) && info.statsText() != null && !info.statsText().isBlank()) {
                entry.statsText = info.statsText();
            }
            if ((entry.rarity == null || entry.rarity.isBlank()) && info.rarity() != null) {
                entry.rarity = info.rarity();
            }
            if ((entry.stackOrDurability == null || entry.stackOrDurability.isBlank()) && info.stackOrDurability() != null) {
                entry.stackOrDurability = info.stackOrDurability();
            }
            entry.totalQuantity += quantity;
            entry.dropEvents += 1;
        }
    }

    private String sessionStartedAt = LocalDateTime.now().format(TS_FORMAT);
    private String lastUpdatedAt = sessionStartedAt;
    private final Map<String, MobEntry> mobs = new LinkedHashMap<>();
    private final List<RawEvent> unsentEvents = new ArrayList<>();
    private final Set<String> syncedEventIds = new LinkedHashSet<>();
    private final Set<String> seenMobKeys = new LinkedHashSet<>();
    private int totalKills;
    private int totalDropItems;
    private String lastMobName = "";
    private String lastDropMobName = "";
    private String lastDropText = "";

    public synchronized RawEvent recordKill(String playerName, int floorNumber, String floorName,
                                            String mobName, String mobId, boolean elite) {
        LocalDateTime now = LocalDateTime.now();
        String ts = now.format(TS_FORMAT);
        MobEntry entry = getOrCreateMob(floorNumber, floorName, mobName, mobId);
        entry.kills += 1;
        totalKills += 1;
        lastMobName = mobName;
        lastUpdatedAt = ts;

        RawEvent event = new RawEvent(
                UUID.randomUUID().toString(),
                ts,
                "",
                "KILL",
                entry.floorNumber,
                entry.floorName,
                mobName,
                mobId,
                elite,
                "",
                "",
                0,
                "COMBAT",
                "",
                "",
                ""
        );
        unsentEvents.add(event);
        return event;
    }

    public synchronized RawEvent recordSeenIfNew(String playerName, int floorNumber, String floorName,
                                                 String mobName, String mobId, boolean elite) {
        if (mobName == null || mobName.isBlank()) {
            return null;
        }
        String safeFloor = (floorName == null || floorName.isBlank()) ? "Unknown Floor" : floorName;
        int safeFloorNumber = floorNumber > 0 ? floorNumber : 9999;
        String key = safeFloorNumber + "|" + safeFloor + "|" + mobName + "|" + elite;
        if (!seenMobKeys.add(key)) {
            return null;
        }
        trimSetToLimit(seenMobKeys, MAX_SYNCED_ID_CACHE);

        String ts = LocalDateTime.now().format(TS_FORMAT);
        lastUpdatedAt = ts;
        RawEvent event = new RawEvent(
                UUID.randomUUID().toString(),
                ts,
                "",
                "SEEN",
                safeFloorNumber,
                safeFloor,
                mobName,
                mobId,
                elite,
                "",
                "",
                0,
                "SEEN",
                "",
                "",
                ""
        );
        unsentEvents.add(event);
        return event;
    }

    public synchronized RawEvent recordDrop(String playerName, int floorNumber, String floorName,
                                            String mobName, String mobId, boolean elite,
                                            ItemInfo info, int quantity, String source) {
        if (quantity <= 0) {
            return null;
        }
        LocalDateTime now = LocalDateTime.now();
        String ts = now.format(TS_FORMAT);
        MobEntry entry = getOrCreateMob(floorNumber, floorName, mobName, mobId);
        entry.addDrop(info, quantity);
        totalDropItems += quantity;
        lastDropMobName = mobName;
        lastDropText = info.displayName() + " x" + quantity;
        lastUpdatedAt = ts;

        RawEvent event = new RawEvent(
                UUID.randomUUID().toString(),
                ts,
                "",
                "DROP",
                entry.floorNumber,
                entry.floorName,
                mobName,
                mobId,
                elite,
                info.displayName(),
                info.itemId(),
                quantity,
                source,
                safeString(info.rarity(), ""),
                safeString(info.stackOrDurability(), ""),
                safeString(info.statsText(), "")
        );
        unsentEvents.add(event);
        return event;
    }

    private MobEntry getOrCreateMob(int floorNumber, String floorName, String mobName, String mobId) {
        String safeFloor = (floorName == null || floorName.isBlank()) ? "Unknown Floor" : floorName;
        String key = floorNumber + "|" + safeFloor + "|" + mobName + "|" + mobId;
        return mobs.computeIfAbsent(key, k -> new MobEntry(floorNumber, safeFloor, mobName, mobId));
    }

    public synchronized List<RawEvent> snapshotUnsentEvents(int maxBatch) {
        if (unsentEvents.isEmpty()) {
            return List.of();
        }
        int limit = Math.min(maxBatch, unsentEvents.size());
        return List.copyOf(unsentEvents.subList(0, limit));
    }

    public synchronized boolean hasUnsentEvents() {
        return !unsentEvents.isEmpty();
    }

    public synchronized int getUnsentCount() {
        return unsentEvents.size();
    }

    public synchronized void markEventsSynced(Collection<String> acknowledgedIds) {
        if (acknowledgedIds == null || acknowledgedIds.isEmpty()) {
            return;
        }
        Set<String> ackSet = new HashSet<>(acknowledgedIds);
        unsentEvents.removeIf(ev -> ackSet.contains(ev.eventId()));
        for (String id : acknowledgedIds) {
            if (id != null && !id.isBlank()) {
                syncedEventIds.add(id);
            }
        }
        trimSyncedIdCache();
    }

    private void trimSyncedIdCache() {
        trimSetToLimit(syncedEventIds, MAX_SYNCED_ID_CACHE);
    }

    private static void trimSetToLimit(Set<String> set, int max) {
        while (set.size() > max) {
            Iterator<String> it = set.iterator();
            if (it.hasNext()) {
                it.next();
                it.remove();
            } else {
                break;
            }
        }
    }

    public synchronized void loadFromSnapshot(StatsSnapshot loaded) {
        if (loaded == null) {
            return;
        }
        mobs.clear();
        unsentEvents.clear();
        syncedEventIds.clear();
        seenMobKeys.clear();
        totalKills = 0;
        totalDropItems = 0;

        if (loaded.sessionStartedAt() != null && !loaded.sessionStartedAt().isBlank()) {
            sessionStartedAt = loaded.sessionStartedAt();
        }
        if (loaded.lastUpdatedAt() != null && !loaded.lastUpdatedAt().isBlank()) {
            lastUpdatedAt = loaded.lastUpdatedAt();
        }
        if (loaded.syncedEventIds() != null) {
            for (String id : loaded.syncedEventIds()) {
                if (id != null && !id.isBlank()) {
                    syncedEventIds.add(id);
                }
            }
            trimSyncedIdCache();
        }
        if (loaded.seenMobKeys() != null) {
            for (String key : loaded.seenMobKeys()) {
                if (key != null && !key.isBlank()) {
                    seenMobKeys.add(key);
                }
            }
            trimSetToLimit(seenMobKeys, MAX_SYNCED_ID_CACHE);
        }
        if (loaded.unsentEvents() != null) {
            for (RawEvent ev : loaded.unsentEvents()) {
                if (ev != null && ev.eventId() != null && !syncedEventIds.contains(ev.eventId())) {
                    unsentEvents.add(ev);
                }
            }
        }
        if (loaded.mobs() != null) {
            for (MobSnapshot mobSnap : loaded.mobs()) {
                if (mobSnap == null || mobSnap.mobName() == null) {
                    continue;
                }
                int fNum = mobSnap.floorNumber() > 0 ? mobSnap.floorNumber() : 9999;
                String fName = (mobSnap.floorName() == null || mobSnap.floorName().isBlank())
                        ? "Unknown Floor" : mobSnap.floorName();
                MobEntry mob = getOrCreateMob(fNum, fName, mobSnap.mobName(),
                        mobSnap.mobId() == null ? "" : mobSnap.mobId());
                mob.kills = Math.max(0, mobSnap.kills());
                totalKills += mob.kills;
                if (mobSnap.drops() != null) {
                    for (ItemDropSnapshot dropSnap : mobSnap.drops()) {
                        if (dropSnap == null || dropSnap.itemName() == null) {
                            continue;
                        }
                        String stats = dropSnap.statsText() == null ? "" : dropSnap.statsText();
                        String rarity = dropSnap.rarity() == null ? "" : dropSnap.rarity();
                        String stackDur = dropSnap.stackOrDurability() == null ? "" : dropSnap.stackOrDurability();
                        String itemId = dropSnap.itemId() == null ? "" : dropSnap.itemId();
                        String itemKey = dropSnap.itemName() + "|" + itemId + "|" + stats;
                        ItemDropEntry drop = new ItemDropEntry(dropSnap.itemName(), itemId, rarity, stackDur, stats);
                        drop.totalQuantity = Math.max(0, dropSnap.totalQuantity());
                        drop.dropEvents = Math.max(0, dropSnap.dropEvents());
                        mob.drops.put(itemKey, drop);
                        totalDropItems += drop.totalQuantity;
                    }
                }
            }
        }
    }

    public synchronized void reset() {
        mobs.clear();
        unsentEvents.clear();
        syncedEventIds.clear();
        seenMobKeys.clear();
        totalKills = 0;
        totalDropItems = 0;
        lastMobName = "";
        lastDropMobName = "";
        lastDropText = "";
        sessionStartedAt = LocalDateTime.now().format(TS_FORMAT);
        lastUpdatedAt = sessionStartedAt;
    }

    public synchronized StatsSnapshot createSnapshot() {
        List<MobSnapshot> mobList = new ArrayList<>(mobs.size());
        for (MobEntry mob : mobs.values()) {
            List<ItemDropSnapshot> dropList = new ArrayList<>(mob.drops.size());
            for (ItemDropEntry drop : mob.drops.values()) {
                dropList.add(new ItemDropSnapshot(
                        drop.itemName,
                        drop.itemId,
                        drop.rarity,
                        drop.stackOrDurability,
                        drop.statsText,
                        drop.totalQuantity,
                        drop.dropEvents
                ));
            }
            dropList.sort(Comparator.comparingInt(ItemDropSnapshot::totalQuantity).reversed()
                    .thenComparing(ItemDropSnapshot::itemName, String.CASE_INSENSITIVE_ORDER));

            mobList.add(new MobSnapshot(mob.floorNumber, mob.floorName, mob.mobName, mob.mobId,
                    mob.kills, List.copyOf(dropList)));
        }

        mobList.sort(Comparator.comparingInt(MobSnapshot::floorNumber)
                .thenComparing(MobSnapshot::floorName, String.CASE_INSENSITIVE_ORDER)
                .thenComparing(Comparator.comparingInt(MobSnapshot::kills).reversed())
                .thenComparing(MobSnapshot::mobName, String.CASE_INSENSITIVE_ORDER));

        return new StatsSnapshot(sessionStartedAt, lastUpdatedAt, totalKills, totalDropItems,
                List.copyOf(mobList), List.copyOf(unsentEvents), List.copyOf(syncedEventIds),
                List.copyOf(seenMobKeys));
    }

    private static String safeString(String value, String fallback) {
        return (value == null || value.isBlank()) ? fallback : value;
    }

    public synchronized int getTotalKills() {
        return totalKills;
    }

    public synchronized int getTotalDropItems() {
        return totalDropItems;
    }

    public synchronized int getSeenMobCount() {
        return seenMobKeys.size();
    }

    public synchronized String getLastMobName() {
        return lastMobName;
    }

    public synchronized String getLastDropMobName() {
        return lastDropMobName.isBlank() ? lastMobName : lastDropMobName;
    }

    public synchronized String getLastDropText() {
        return lastDropText;
    }
}
