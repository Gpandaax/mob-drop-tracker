package com.mobdroptracker;

import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.ChatFormatting;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.ChatScreen;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.world.Container;
import net.minecraft.world.entity.Avatar;
import net.minecraft.world.entity.Display;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.OwnableEntity;
import net.minecraft.world.entity.TamableAnimal;
import net.minecraft.world.entity.ambient.AmbientCreature;
import net.minecraft.world.entity.animal.Animal;
import net.minecraft.world.entity.animal.equine.AbstractHorse;
import net.minecraft.world.entity.animal.fish.WaterAnimal;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.npc.villager.AbstractVillager;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.ItemStackTemplate;
import net.minecraft.world.item.ItemUseAnimation;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.item.component.BundleContents;
import net.minecraft.world.item.component.ItemContainerContents;
import net.minecraft.world.item.component.UseRemainder;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.AbstractChestBlock;
import net.minecraft.world.level.block.BarrelBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.DispenserBlock;
import net.minecraft.world.level.block.HopperBlock;
import net.minecraft.world.level.block.ShulkerBoxBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.LidBlockEntity;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.attachment.AttachmentType;
import net.neoforged.neoforge.client.ClientTooltipFlag;
import net.neoforged.neoforge.client.event.InputEvent;
import net.neoforged.neoforge.registries.NeoForgeRegistries;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Tracks engaged mobs, mob deaths/shatters, world item drops, and direct-to-inventory drops on the client.
 */
public final class DropTrackerEngine {
    private static final Pattern FLOOR_PATTERN = Pattern.compile("floor[_-]?(\\d+)", Pattern.CASE_INSENSITIVE);
    private static final Pattern HEALTH_SUFFIX = Pattern.compile("\\s*(?:\\[[^\\]]*(?:HP|❤|█|▓|▒|░)[^\\]]*]|\\(\\s*\\d+(?:\\.\\d+)?%\\s*\\)|\\d+(?:\\.\\d+)?\\s*/\\s*\\d+(?:\\.\\d+)?\\s*(?:HP|❤)?|❤.*)\\s*$", Pattern.CASE_INSENSITIVE);
    private static final Pattern PURE_HEALTH_LINE = Pattern.compile("^(?:[█▓▒░|]+|\\d+(?:\\.\\d+)?\\s*/\\s*\\d+(?:\\.\\d+)?\\s*(?:HP|❤)?|HP[:\\s].*|\\d+(?:\\.\\d+)?%)$", Pattern.CASE_INSENSITIVE);

    private record FloorInfo(int floorNumber, String floorName) {
    }

    private record ResolvedName(String name, boolean fromLabel) {
    }

    private record NameKey(String itemId, String displayName) {
        static NameKey of(ItemStack stack) {
            String id = BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
            String cleanName = stripFormatting(EnglishTextResolver.getEnglishHoverName(stack));
            if (cleanName.isBlank()) {
                cleanName = id;
            }
            return new NameKey(id, cleanName);
        }
    }

    private record ItemSignature(String itemId, String displayName, int componentHash) {
        static ItemSignature of(ItemStack stack) {
            String id = BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
            String cleanName = stripFormatting(EnglishTextResolver.getEnglishHoverName(stack));
            if (cleanName.isBlank()) {
                cleanName = id;
            }
            ItemStack normalized = stack;
            if (stack.has(DataComponents.DAMAGE)) {
                normalized = stack.copy();
                normalized.remove(DataComponents.DAMAGE);
            }
            return new ItemSignature(id, cleanName, ItemStack.hashItemAndComponents(normalized));
        }
    }

    private static final class MobSnapshot {
        final int entityId;
        int floorNumber;
        String floorName;
        String mobName;
        boolean hasLabelName;
        String mobId;
        boolean elite;
        Vec3 lastPos;
        float lastHealth;
        long lastHurtAtMs;
        final long firstSeenAtMs;
        long lastSeenAtMs;
        boolean dying;
        boolean seenLogged;
        boolean npcOrPet;

        MobSnapshot(int entityId, int floorNumber, String floorName, String mobName, boolean hasLabelName, String mobId,
                    boolean elite, Vec3 lastPos, float lastHealth, boolean dying, boolean npcOrPet, long now) {
            this.entityId = entityId;
            this.floorNumber = floorNumber;
            this.floorName = floorName;
            this.mobName = mobName;
            this.hasLabelName = hasLabelName;
            this.mobId = mobId;
            this.elite = elite;
            this.lastPos = lastPos;
            this.lastHealth = lastHealth;
            this.dying = dying;
            this.npcOrPet = npcOrPet;
            this.firstSeenAtMs = now;
            this.lastSeenAtMs = now;
        }
    }

    private static final class EngagedMob {
        final int entityId;
        int floorNumber;
        String floorName;
        String mobName;
        boolean hasLabelName;
        String mobId;
        boolean elite;
        Vec3 lastPos;
        float lastHealth;
        int lastHurtTime;
        long lastHitTimeMs;
        boolean killRecorded;

        EngagedMob(int entityId, int floorNumber, String floorName, String mobName, boolean hasLabelName, String mobId,
                   boolean elite, Vec3 lastPos, float lastHealth, int lastHurtTime, long lastHitTimeMs) {
            this.entityId = entityId;
            this.floorNumber = floorNumber;
            this.floorName = floorName;
            this.mobName = mobName;
            this.hasLabelName = hasLabelName;
            this.mobId = mobId;
            this.elite = elite;
            this.lastPos = lastPos;
            this.lastHealth = lastHealth;
            this.lastHurtTime = lastHurtTime;
            this.lastHitTimeMs = lastHitTimeMs;
        }
    }

    private static final class KillWindow {
        final int floorNumber;
        final String floorName;
        final String mobName;
        final String mobId;
        final boolean elite;
        final Vec3 deathPos;
        final long killedAtMs;
        boolean hasReceivedInventoryDrop;
        long firstInventoryDropAtMs;
        boolean ambiguousOverlap;

        KillWindow(int floorNumber, String floorName, String mobName, String mobId, boolean elite, Vec3 deathPos, long killedAtMs) {
            this.floorNumber = floorNumber;
            this.floorName = floorName;
            this.mobName = mobName;
            this.mobId = mobId;
            this.elite = elite;
            this.deathPos = deathPos;
            this.killedAtMs = killedAtMs;
        }

        boolean isWithinRawInventoryWindow(long detectedAtMs, long inventoryWindowMs) {
            if (detectedAtMs < killedAtMs - PRE_KILL_INVENTORY_BUFFER_MS) {
                return false;
            }
            return detectedAtMs - killedAtMs <= inventoryWindowMs;
        }

        boolean canAcceptInventoryDrop(long detectedAtMs, long inventoryWindowMs) {
            if (!isWithinRawInventoryWindow(detectedAtMs, inventoryWindowMs)) {
                return false;
            }
            if (hasReceivedInventoryDrop && (detectedAtMs - firstInventoryDropAtMs > POST_FIRST_DROP_GRACE_MS)) {
                return false;
            }
            return true;
        }

        void markInventoryDropReceived(long dropAtMs) {
            if (!hasReceivedInventoryDrop) {
                hasReceivedInventoryDrop = true;
                firstInventoryDropAtMs = dropAtMs;
            }
        }
    }

    private static final class PendingDespawnKill {
        final EngagedMob mob;
        final long leftAtMs;
        final boolean damagedOrEngaged;

        PendingDespawnKill(EngagedMob mob, long leftAtMs, boolean damagedOrEngaged) {
            this.mob = mob;
            this.leftAtMs = leftAtMs;
            this.damagedOrEngaged = damagedOrEngaged;
        }
    }

    private static final class RecentDeathSound {
        final String soundId;
        final String entityHint;
        final Vec3 pos;
        final long playedAtMs;
        boolean consumed;

        RecentDeathSound(String soundId, String entityHint, Vec3 pos, long playedAtMs) {
            this.soundId = soundId;
            this.entityHint = entityHint;
            this.pos = pos;
            this.playedAtMs = playedAtMs;
        }
    }

    private static final class UncreditedDeath {
        final int entityId;
        final String mobName;
        final String mobId;
        final boolean elite;
        final long diedAtMs;

        UncreditedDeath(int entityId, String mobName, String mobId, boolean elite, long diedAtMs) {
            this.entityId = entityId;
            this.mobName = mobName;
            this.mobId = mobId;
            this.elite = elite;
            this.diedAtMs = diedAtMs;
        }
    }

    private static final class TrackedWorldItem {
        final int entityId;
        final long seenAtMs;
        boolean processed;
        boolean attributedToKill;
        ItemSignature signature;
        DropStats.ItemInfo itemInfo;
        int count;

        TrackedWorldItem(int entityId, long seenAtMs) {
            this.entityId = entityId;
            this.seenAtMs = seenAtMs;
        }
    }

    private static final class RecentWorldPickup {
        final ItemSignature signature;
        int remainingCount;
        final long pickedUpAtMs;

        RecentWorldPickup(ItemSignature signature, int remainingCount, long pickedUpAtMs) {
            this.signature = signature;
            this.remainingCount = remainingCount;
            this.pickedUpAtMs = pickedUpAtMs;
        }
    }

    private static final class PendingInventoryDrop {
        final ItemSignature signature;
        final DropStats.ItemInfo itemInfo;
        int remainingCount;
        final long detectedAtMs;
        final boolean interactKeyDownAtDetect;

        PendingInventoryDrop(ItemSignature signature, DropStats.ItemInfo itemInfo, int remainingCount,
                             long detectedAtMs, boolean interactKeyDownAtDetect) {
            this.signature = signature;
            this.itemInfo = itemInfo;
            this.remainingCount = remainingCount;
            this.detectedAtMs = detectedAtMs;
            this.interactKeyDownAtDetect = interactKeyDownAtDetect;
        }
    }

    private final DropStats stats = new DropStats();
    private final Map<Integer, MobSnapshot> nearbyMobSnapshots = new HashMap<>();
    private final Map<Integer, EngagedMob> engagedMobs = new HashMap<>();
    private final Map<String, String> baseNameByMobId = new HashMap<>();
    private final List<KillWindow> activeKillWindows = new ArrayList<>();
    private final List<PendingDespawnKill> pendingDespawnKills = new ArrayList<>();
    private final List<RecentDeathSound> recentDeathSounds = new ArrayList<>();
    private final Map<Integer, UncreditedDeath> recentUncreditedDeaths = new HashMap<>();
    private final Map<Integer, TrackedWorldItem> worldItems = new HashMap<>();
    private final List<RecentWorldPickup> recentWorldPickups = new ArrayList<>();
    private final List<PendingInventoryDrop> pendingInventoryDrops = new ArrayList<>();

    private static final long INTERACT_PICKUP_SUPPRESS_MS = 2000L;
    private static final long CHEST_INTERACT_SUPPRESS_MS = 4000L;
    private static final long CONTAINER_CLOSE_COOLDOWN_MS = 2000L;
    private static final long INVENTORY_UI_INTERACT_SUPPRESS_MS = 3000L;
    private static final long CONSUMABLE_REMAINDER_SUPPRESS_MS = 3000L;
    private static final long MULTI_MOB_AMBIGUITY_WINDOW_MS = 3000L;
    private static final double MULTI_MOB_WORLD_TIE_MARGIN = 0.5;
    private static final long COMBAT_ACTION_WINDOW_MS = 6000L;
    private static final double MAX_PLAYER_STRIKE_DISTANCE = 14.0;
    private static final double UNCREDITED_DEATH_AMBIGUITY_RADIUS_SQ = 64.0;
    private static final long INVENTORY_SETTLE_MS = 500L;
    private static final long PRE_KILL_INVENTORY_BUFFER_MS = 1000L;
    private static final long POST_FIRST_DROP_GRACE_MS = 1200L;
    private static final long FRESH_KILL_MATCH_MS = 1500L;
    private static final long WORLD_ITEM_CACHE_MS = 360000L; // 6 minutes (covers 5-minute ground item lifetime)
    private static final Set<String> COMMON_CONSUMABLE_REMAINDER_IDS = Set.of(
            "minecraft:glass_bottle",
            "minecraft:bowl",
            "minecraft:bucket"
    );
    private static final String SAO_INTERACT_KEY_NAME = "key.saomod.interact";
    private static final java.util.Set<String> SAO_COMBAT_KEY_NAMES = java.util.Set.of(
            "key.saomod.soul_art",
            "key.saomod.soul_fusion",
            "key.saomod.resonate",
            "key.saomod.dash",
            "key.saomod.guard",
            "key.saomod.switch_stance",
            "key.saomod.switch_off_hand"
    );
    private static final Pattern CONTAINER_NAME_PATTERN = Pattern.compile(
            "chest|barrel|shulker|crate|coffer|cabinet|locker|drawer|cupboard|wardrobe|pantry|storage|stash|vault|safe|cache|loot|treasure|supply|urn|basket|pack|backpack|pouch|bag|satchel|sack|lunchbox|quiver|holster|belt|shop|merchant|trade|auction|mail|reward|bank|furnace|anvil|crafting|smithing|enchant|grindstone|loom|stonecutter|brewing|cartography|hopper|dispenser|dropper",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern ELITE_NAME_PATTERN = Pattern.compile("\\bElite\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern ELITE_VARIANT_FALLBACK_PATTERN = Pattern.compile("^Sun-gilded\\b", Pattern.CASE_INSENSITIVE);
    private static final Set<String> KNOWN_VARIANT_PREFIXES = Set.of(
            "abyssal",
            "amber",
            "ashen",
            "bleached",
            "cinder",
            "crimson",
            "glacial",
            "gloom",
            "grave",
            "jade",
            "molten",
            "mossgrown",
            "pale",
            "russet",
            "sandy",
            "shadow",
            "spectral",
            "sulphur",
            "tide-touched"
    );
    private static final Pattern PET_TAG_PATTERN = Pattern.compile(
            "\\[(?:Hungry|Starving|Full|Happy|Content|Satisfied|Satiated|Fed|Well-Fed|Healthy|Loyal|Tamed|Bonded|Tired|Sleeping|Resting|Sit|Sitting|Stand|Standing|Follow|Following|Stay|Staying|Guard|Guarding|Assist|Assisting|Pet|Companion|Summon|Mount)\\]|\\b(?:Owner|Tamed\\s+by|Owned\\s+by|Master)\\s*:",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern NPC_OR_PET_ID_PATTERN = Pattern.compile(
            ":(?:guest|garrison|forgemaster|villager|townsperson|npc|merchant|shopkeeper|vendor|banker|blacksmith|innkeeper|auctioneer|summon|pet|companion)(?:_|$)",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern NPC_NAME_PATTERN = Pattern.compile(
            "^(?:Townsperson|Villager|Guest|Garrison(?:\\s+\\w+)?|Merchant|Shopkeeper|Blacksmith|Forgemaster|Innkeeper|Banker|Postmaster|Auctioneer|Vendor|Bartender|City\\s+Guard|Town\\s+Guard|Quest\\s+Giver)$",
            Pattern.CASE_INSENSITIVE);

    private Map<ItemSignature, Integer> lastInventoryCounts = new HashMap<>();
    private Map<NameKey, Integer> lastInventoryCountsByName = new HashMap<>();
    private boolean inventoryInitialized = false;
    private AbstractContainerMenu lastObservedMenu = null;
    private boolean externalContainerWasOpen = false;
    private KeyMapping cachedInteractKey = null;
    private boolean interactKeySearched = false;
    private final List<KeyMapping> cachedCombatKeys = new ArrayList<>();
    private boolean combatKeysSearched = false;
    private final Map<Integer, Vec3> recentPlayerProjectilePos = new HashMap<>();
    private final Map<Integer, Long> recentPlayerProjectileAtMs = new HashMap<>();
    private long lastInteractPickupMs = 0L;
    private long lastChestInteractMs = 0L;
    private Vec3 lastChestInteractPos = null;
    private long lastExternalContainerClosedMs = 0L;
    private long lastInventoryUiInteractMs = 0L;
    private long lastConsumableUseMs = 0L;
    private final Map<String, Long> recentUseRemainders = new HashMap<>();
    private long lastSelfDropMs = 0L;
    private long lastCombatActionMs = 0L;
    private boolean summaryDirty = false;
    private long lastSummaryFlushMs = 0L;

    private boolean trackingEnabled = true;
    private boolean hudEnabled = true;
    private boolean initializedFromConfig = false;
    private boolean wasInSurvivalMode = false;

    public void syncConfigDefaultsIfNeeded() {
        if (!initializedFromConfig) {
            trackingEnabled = ClientConfig.DEFAULT_ENABLED.get();
            hudEnabled = ClientConfig.SHOW_HUD.get();
            initializedFromConfig = true;
        }
    }

    public boolean isTrackingEnabled() {
        return trackingEnabled;
    }

    private boolean isTrackingActive() {
        return trackingEnabled && BuildIntegrity.isValid() && !UpdateChecker.isBlockedByMinVersion();
    }

    public boolean isHudEnabled() {
        return hudEnabled;
    }

    public DropStats getStats() {
        return stats;
    }

    public void setTrackingEnabled(boolean enabled, boolean notifyUser) {
        if (this.trackingEnabled == enabled) {
            return;
        }
        this.trackingEnabled = enabled;
        resetTransientState();
        if (enabled) {
            snapshotInventoryBaseline();
        } else {
            flushSummariesNow();
        }
        if (notifyUser) {
            LocalPlayer player = Minecraft.getInstance().player;
            if (player != null) {
                Component msg = Component.literal("[Mob Drop Tracker] ")
                        .withStyle(ChatFormatting.GOLD)
                        .append(Component.literal(enabled ? "Tracking ENABLED" : "Tracking PAUSED")
                                .withStyle(enabled ? ChatFormatting.GREEN : ChatFormatting.RED));
                player.sendOverlayMessage(msg);
            }
        }
    }

    public void toggleTracking() {
        setTrackingEnabled(!trackingEnabled, true);
    }

    public void toggleHud() {
        hudEnabled = !hudEnabled;
        LocalPlayer player = Minecraft.getInstance().player;
        if (player != null) {
            player.sendOverlayMessage(Component.literal("[Mob Drop Tracker] HUD " + (hudEnabled ? "SHOWN" : "HIDDEN"))
                    .withStyle(ChatFormatting.AQUA));
        }
    }

    public void onLoggedIn() {
        syncConfigDefaultsIfNeeded();
        resetTransientState();
        snapshotInventoryBaseline();
    }

    public void onLoggedOut() {
        flushSummariesNow();
        resetTransientState();
    }

    public void resetSession() {
        stats.reset();
        resetTransientState();
        snapshotInventoryBaseline();
        flushSummariesNow();
    }

    public void flushSummariesNow() {
        CommunitySync.flushAsync(stats);
        summaryDirty = false;
        lastSummaryFlushMs = System.currentTimeMillis();
    }

    private void resetTransientState() {
        nearbyMobSnapshots.clear();
        engagedMobs.clear();
        activeKillWindows.clear();
        pendingDespawnKills.clear();
        recentDeathSounds.clear();
        recentUncreditedDeaths.clear();
        worldItems.clear();
        recentWorldPickups.clear();
        pendingInventoryDrops.clear();
        recentPlayerProjectilePos.clear();
        recentPlayerProjectileAtMs.clear();
        lastInventoryCounts.clear();
        lastInventoryCountsByName.clear();
        inventoryInitialized = false;
        lastObservedMenu = null;
        externalContainerWasOpen = false;
        lastChestInteractMs = 0L;
        lastChestInteractPos = null;
        lastExternalContainerClosedMs = 0L;
        lastInventoryUiInteractMs = 0L;
        lastConsumableUseMs = 0L;
        recentUseRemainders.clear();
        wasInSurvivalMode = false;
    }

    public void onPlayerAttack(Entity target) {
        Minecraft mc = Minecraft.getInstance();
        if (!isTrackingActive() || isSurvivalMode(mc)) {
            return;
        }
        long now = System.currentTimeMillis();
        lastCombatActionMs = now;
        if (mc.level != null && target instanceof LivingEntity living && isTrackableMob(living)) {
            engageMob(mc.level, living, now);
        }
    }

    public void onCombatInput(boolean isAttack) {
        Minecraft mc = Minecraft.getInstance();
        if (!isTrackingActive() || isSurvivalMode(mc)) {
            return;
        }
        LocalPlayer player = mc.player;
        ClientLevel level = mc.level;
        if (player == null || level == null) {
            return;
        }
        if (isContainerOpen(mc, player)) {
            return;
        }

        long now = System.currentTimeMillis();
        if (isAttack) {
            lastCombatActionMs = now;
        } else if (mc.hitResult instanceof BlockHitResult bhr && mc.hitResult.getType() == HitResult.Type.BLOCK
                && isContainerOrLootBlock(level, bhr.getBlockPos())) {
            checkBlockForContainerInteract(level, bhr.getBlockPos(), now);
        } else if (recordConsumableUseIfApplicable(player.getMainHandItem(), now)
                || recordConsumableUseIfApplicable(player.getOffhandItem(), now)) {
            // Using food/consumable items should not extend combat attribution or log empty return containers
        } else {
            lastCombatActionMs = now;
        }

        if (mc.crosshairPickEntity instanceof LivingEntity target && isTrackableMob(target)) {
            lastCombatActionMs = now;
            engageMob(level, target, now);
        }
    }

    public void onBlockInteract(BlockPos pos) {
        if (!isTrackingActive() || pos == null) {
            return;
        }
        ClientLevel level = Minecraft.getInstance().level;
        if (level != null) {
            checkBlockForContainerInteract(level, pos, System.currentTimeMillis());
        }
    }

    public void onScreenOpening(Screen newScreen) {
        if (!isTrackingActive()) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (isExternalContainerScreen(mc, newScreen)) {
            long now = System.currentTimeMillis();
            lastChestInteractMs = now;
            externalContainerWasOpen = true;
        }
    }

    public void onScreenClosing(Screen screen) {
        if (!isTrackingActive()) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (isExternalContainerScreen(mc, screen)
                || (mc.player != null && mc.player.containerMenu != mc.player.inventoryMenu)) {
            lastExternalContainerClosedMs = System.currentTimeMillis();
            externalContainerWasOpen = false;
        }
    }

    public void onScreenMousePressed(Screen screen) {
        if (!isTrackingActive() || screen == null) {
            return;
        }
        onScreenUiInteraction(screen);
        Minecraft mc = Minecraft.getInstance();
        if (isExternalContainerScreen(mc, screen)
                || (mc.player != null && mc.player.containerMenu != mc.player.inventoryMenu)) {
            long now = System.currentTimeMillis();
            lastChestInteractMs = now;
            externalContainerWasOpen = true;
        }
    }

    public void onScreenUiInteraction(Screen screen) {
        if (!isTrackingActive() || screen == null) {
            return;
        }
        if (screen instanceof ChatScreen || screen instanceof PauseScreen) {
            return;
        }
        lastInventoryUiInteractMs = System.currentTimeMillis();
    }

    public void onKeyInput(InputEvent.Key event) {
        Minecraft mc = Minecraft.getInstance();
        if (!isTrackingActive() || isSurvivalMode(mc)) {
            return;
        }
        if (mc.player == null || mc.gui.screen() != null) {
            return;
        }
        int action = event.getAction();
        if (action != GLFW.GLFW_PRESS && action != GLFW.GLFW_REPEAT && action != GLFW.GLFW_RELEASE) {
            return;
        }
        KeyMapping interactKey = getInteractKey(mc);
        boolean matched = interactKey != null
                ? interactKey.matches(event.getKeyEvent())
                : mc.options.keyInventory.matches(event.getKeyEvent());
        if (matched) {
            long now = System.currentTimeMillis();
            lastInteractPickupMs = now;
            if (mc.level != null && mc.hitResult instanceof BlockHitResult bhr && mc.hitResult.getType() == HitResult.Type.BLOCK) {
                checkBlockForContainerInteract(mc.level, bhr.getBlockPos(), now);
            }
        }
        if (action != GLFW.GLFW_RELEASE && isCombatKeyEvent(mc, event)) {
            lastCombatActionMs = System.currentTimeMillis();
        }
    }

    public void onMouseInput(InputEvent.MouseButton.Post event) {
        Minecraft mc = Minecraft.getInstance();
        if (!isTrackingActive() || isSurvivalMode(mc)) {
            return;
        }
        if (mc.player == null || mc.gui.screen() != null) {
            return;
        }
        int action = event.getAction();
        if (action != GLFW.GLFW_PRESS && action != GLFW.GLFW_REPEAT && action != GLFW.GLFW_RELEASE) {
            return;
        }
        KeyMapping interactKey = getInteractKey(mc);
        if (interactKey != null && interactKey.matches(InputConstants.Type.MOUSE.getOrCreate(event.getButton()))) {
            long now = System.currentTimeMillis();
            lastInteractPickupMs = now;
            if (mc.level != null && mc.hitResult instanceof BlockHitResult bhr && mc.hitResult.getType() == HitResult.Type.BLOCK) {
                checkBlockForContainerInteract(mc.level, bhr.getBlockPos(), now);
            }
        }
        if (action != GLFW.GLFW_RELEASE && isCombatMouseEvent(mc, event.getButton())) {
            lastCombatActionMs = System.currentTimeMillis();
        }
    }

    public void onPlaySound(SoundInstance sound) {
        Minecraft mc = Minecraft.getInstance();
        if (!isTrackingActive() || sound == null || isSurvivalMode(mc)) {
            return;
        }
        String id = sound.getIdentifier().toString();
        long now = System.currentTimeMillis();
        Vec3 soundPos = new Vec3(sound.getX(), sound.getY(), sound.getZ());

        if (mc.player != null && isContainerSoundId(id) && mc.player.position().distanceToSqr(soundPos) <= 36.0) {
            lastChestInteractMs = now;
            lastChestInteractPos = soundPos;
        }

        boolean isShatter = id.contains("shatter");
        boolean isDeath = id.contains(".death");
        if (!isShatter && !isDeath) {
            return;
        }
        double maxDistSq = 30.25; // 5.5 blocks
        ClientLevel level = mc.level;

        // A delayed shatter/death sound ~0.5s after a recorded death belongs to that dead mob,
        // not a still-alive neighboring mob standing nearby.
        String soundEntityHint = extractDeathSoundEntityHint(id);
        boolean recentKillAtSoundPos = hasRecentKillNear(soundPos, 16.0, 1500L, now, soundEntityHint);

        // Priority 1: Active engaged mobs near the sound that are ALREADY dead/dying or missing from the level.
        // Never falsely mark a still-alive neighboring engaged mob as killed on sound.
        EngagedMob bestEngaged = null;
        double bestDistSq = maxDistSq;
        for (EngagedMob mob : engagedMobs.values()) {
            if (mob.killRecorded) {
                continue;
            }
            if (level != null) {
                Entity entity = level.getEntity(mob.entityId);
                if (entity instanceof LivingEntity living && !isEntityDeadOrDying(living)) {
                    continue;
                }
            }
            if (soundEntityHint != null && !doesSoundHintMatchMob(soundEntityHint, mob.mobId, mob.mobName)) {
                continue;
            }
            double distSq = mob.lastPos.distanceToSqr(soundPos);
            if (distSq <= bestDistSq) {
                bestDistSq = distSq;
                bestEngaged = mob;
            }
        }
        if (bestEngaged != null) {
            recordMobKill(bestEngaged, now);
            debugChat("Kill confirmed via sound (" + id + "): " + bestEngaged.mobName);
            return;
        }

        // Priority 2: Recently despawned/shattered mobs near the sound (prefer damaged/engaged over unconfirmed)
        PendingDespawnKill bestPending = null;
        bestDistSq = maxDistSq;
        for (PendingDespawnKill pending : pendingDespawnKills) {
            if (now - pending.leftAtMs > 1500L) {
                continue;
            }
            if (soundEntityHint != null && !doesSoundHintMatchMob(soundEntityHint, pending.mob.mobId, pending.mob.mobName)) {
                continue;
            }
            double distSq = pending.mob.lastPos.distanceToSqr(soundPos);
            if (distSq <= maxDistSq) {
                boolean betterPriority = bestPending == null
                        || (pending.damagedOrEngaged && !bestPending.damagedOrEngaged)
                        || (pending.damagedOrEngaged == bestPending.damagedOrEngaged && distSq < bestDistSq);
                if (betterPriority) {
                    bestDistSq = distSq;
                    bestPending = pending;
                }
            }
        }
        if (bestPending != null) {
            pendingDespawnKills.remove(bestPending);
            recordMobKill(bestPending.mob, bestPending.leftAtMs);
            debugChat("Kill confirmed via shatter sound (" + id + "): " + bestPending.mob.mobName);
            return;
        }

        // Priority 3: Catch unengaged mobs that are actually dead/dying near the sound during active combat
        if (level != null && mc.player != null && (now - lastCombatActionMs <= COMBAT_ACTION_WINDOW_MS)) {
            double searchRadius = Math.sqrt(maxDistSq) + 1.0;
            AABB soundBox = new AABB(soundPos.x - searchRadius, soundPos.y - searchRadius, soundPos.z - searchRadius,
                    soundPos.x + searchRadius, soundPos.y + searchRadius, soundPos.z + searchRadius);
            List<LivingEntity> dyingMatches = new ArrayList<>();
            for (LivingEntity living : level.getEntitiesOfClass(LivingEntity.class, soundBox, this::isTrackableMob)) {
                if (engagedMobs.containsKey(living.getId()) || !isEntityDeadOrDying(living)) {
                    continue;
                }
                String mobId = BuiltInRegistries.ENTITY_TYPE.getKey(living.getType()).toString();
                MobSnapshot snap = nearbyMobSnapshots.get(living.getId());
                if (snap != null && snap.npcOrPet) {
                    continue;
                }
                String mobName = snap != null && !snap.mobName.isBlank()
                        ? snap.mobName
                        : normalizeMobName(resolveMobName(level, living), mobId, resolveMobElite(level, living, ""), false);
                if (soundEntityHint != null && !doesSoundHintMatchMob(soundEntityHint, mobId, mobName)) {
                    continue;
                }
                if (isNpcOrPlayerPet(level, living, mobId, mobName)) {
                    continue;
                }
                double distSq = living.position().distanceToSqr(soundPos);
                if (distSq > maxDistSq) {
                    continue;
                }
                if (isLikelyPlayerStrike(level, mc.player, living)) {
                    dyingMatches.add(living);
                } else if (living.distanceToSqr(mc.player) <= UNCREDITED_DEATH_AMBIGUITY_RADIUS_SQ) {
                    boolean elite = (snap != null && snap.elite) || resolveMobElite(level, living, mobName);
                    recordUncreditedNearbyDeath(living.getId(), mobName, mobId, elite, now);
                }
            }
            if (!dyingMatches.isEmpty()) {
                for (LivingEntity dyingMob : dyingMatches) {
                    engageMob(level, dyingMob, now);
                    EngagedMob engaged = engagedMobs.get(dyingMob.getId());
                    if (engaged != null && !engaged.killRecorded) {
                        recordMobKill(engaged, now);
                        debugChat("Kill confirmed via sound (" + id + "): " + engaged.mobName);
                    }
                }
                return;
            }
        }

        // If the sound played just before entity removal arrives on the client, cache it briefly
        // so onEntityLeaveLevel can confirm the exact mob that actually vanishes.
        if (!recentKillAtSoundPos) {
            recentDeathSounds.add(new RecentDeathSound(id, soundEntityHint, soundPos, now));
        }
    }

    public void onEntityJoinLevel(Entity entity) {
        Minecraft mc = Minecraft.getInstance();
        if (!isTrackingActive() || isSurvivalMode(mc)) {
            return;
        }
        if (entity instanceof ItemEntity itemEntity) {
            long now = System.currentTimeMillis();
            worldItems.computeIfAbsent(itemEntity.getId(), id -> new TrackedWorldItem(id, now));
        }
    }

    public void onEntityLeaveLevel(Entity entity) {
        Minecraft mc = Minecraft.getInstance();
        if (!isTrackingActive() || isSurvivalMode(mc)) {
            return;
        }
        long now = System.currentTimeMillis();

        if (entity instanceof ItemEntity itemEntity) {
            TrackedWorldItem tracked = worldItems.remove(itemEntity.getId());
            if (mc.player != null && itemEntity.distanceToSqr(mc.player) <= 64.0) {
                ItemStack liveStack = itemEntity.getItem();
                ItemSignature sig = !liveStack.isEmpty()
                        ? ItemSignature.of(liveStack)
                        : (tracked != null ? tracked.signature : null);
                int count = !liveStack.isEmpty()
                        ? liveStack.getCount()
                        : (tracked != null ? tracked.count : 0);
                if (sig != null && count > 0) {
                    int leftover = consumePendingInventoryDrop(sig, count);
                    if (leftover > 0) {
                        recentWorldPickups.add(new RecentWorldPickup(sig, leftover, now));
                    }
                }
            }
            return;
        }

        if (entity instanceof Projectile proj && mc.player != null) {
            Entity owner = proj.getOwner();
            if (owner != null && owner.getUUID().equals(mc.player.getUUID())) {
                recentPlayerProjectilePos.put(proj.getId(), proj.position());
                recentPlayerProjectileAtMs.put(proj.getId(), now);
            }
            return;
        }

        if (entity instanceof LivingEntity living && isTrackableMob(living)) {
            MobSnapshot snap = nearbyMobSnapshots.remove(living.getId());
            EngagedMob engaged = engagedMobs.remove(living.getId());
            if (snap != null && snap.npcOrPet) {
                return;
            }
            boolean dyingNow = living.isDeadOrDying() || living.getHealth() <= 0.0f || living.deathTime > 0;
            if (engaged != null) {
                if (!engaged.killRecorded) {
                    RecentDeathSound matchedSound = consumeMatchingDeathSound(living.position(), engaged.mobId, engaged.mobName, now);
                    if (dyingNow || matchedSound != null) {
                        recordMobKill(engaged, now);
                        if (!dyingNow && matchedSound != null) {
                            debugChat("Kill confirmed via prior sound (" + matchedSound.soundId + "): " + engaged.mobName);
                        }
                    } else if (mc.player != null
                            && now - engaged.lastHitTimeMs <= ClientConfig.KILL_ENGAGEMENT_TIMEOUT_MS.get()
                            && living.distanceToSqr(mc.player) <= 400.0) {
                        pendingDespawnKills.add(new PendingDespawnKill(engaged, now, true));
                    }
                }
            } else if (mc.player != null && mc.level != null) {
                String mobId = BuiltInRegistries.ENTITY_TYPE.getKey(living.getType()).toString();
                FloorInfo floor = resolveFloor(mc.level);
                ResolvedName resolved = snap != null && !snap.mobName.isBlank()
                        ? new ResolvedName(snap.mobName, snap.hasLabelName)
                        : resolveMobNameInfo(mc.level, living);
                boolean elite = (snap != null && snap.elite) || resolveMobElite(mc.level, living, resolved.name());
                String mobName = normalizeMobName(resolved.name(), mobId, elite, resolved.fromLabel());
                if (!isNpcOrPlayerPet(mc.level, living, mobId, mobName)) {
                    boolean tookDamage = living.hurtTime > 0
                            || (snap != null && (living.getHealth() < snap.lastHealth - 0.01f || now - snap.lastHurtAtMs <= 4000L));
                    boolean recentCombat = (now - lastCombatActionMs <= COMBAT_ACTION_WINDOW_MS);
                    boolean hitByProj = hasProjectileNearMob(living, collectRecentProjectilePositions(now));
                    boolean likelyHit = hitByProj || (recentCombat && isLikelyPlayerStrike(mc.level, mc.player, living));
                    RecentDeathSound matchedSound = consumeMatchingDeathSound(living.position(), mobId, mobName, now);
                    double playerDistSq = living.distanceToSqr(mc.player);
                    if ((dyingNow || matchedSound != null) && likelyHit) {
                        EngagedMob candidate = new EngagedMob(living.getId(),
                                snap != null ? snap.floorNumber : floor.floorNumber(),
                                snap != null ? snap.floorName : floor.floorName(),
                                mobName, resolved.fromLabel(), mobId, elite,
                                living.position(), living.getHealth(), living.hurtTime, now);
                        recordMobKill(candidate, now);
                        if (!dyingNow && matchedSound != null) {
                            debugChat("Kill confirmed via prior sound (" + matchedSound.soundId + "): " + candidate.mobName);
                        }
                    } else if (tookDamage && likelyHit && playerDistSq <= 400.0) {
                        EngagedMob candidate = new EngagedMob(living.getId(),
                                snap != null ? snap.floorNumber : floor.floorNumber(),
                                snap != null ? snap.floorName : floor.floorName(),
                                mobName, resolved.fromLabel(), mobId, elite,
                                living.position(), living.getHealth(), living.hurtTime, now);
                        pendingDespawnKills.add(new PendingDespawnKill(candidate, now, true));
                    } else if (!dyingNow && !tookDamage && likelyHit
                            && playerDistSq <= MAX_PLAYER_STRIKE_DISTANCE * MAX_PLAYER_STRIKE_DISTANCE
                            && (snap != null && now - snap.firstSeenAtMs >= 150L)) {
                        // Instant-shatter AoE one-shots can despawn before client health/hurtTime syncs;
                        // queue as unconfirmed so shatter sound confirms or overlapping drops flag ambiguity.
                        EngagedMob candidate = new EngagedMob(living.getId(),
                                snap.floorNumber, snap.floorName,
                                mobName, resolved.fromLabel(), mobId, elite,
                                living.position(), living.getHealth(), living.hurtTime, now);
                        pendingDespawnKills.add(new PendingDespawnKill(candidate, now, false));
                    } else if ((dyingNow || matchedSound != null) && recentCombat
                            && playerDistSq <= UNCREDITED_DEATH_AMBIGUITY_RADIUS_SQ) {
                        recordUncreditedNearbyDeath(living.getId(), mobName, mobId, elite, now);
                    }
                }
            }
        }
    }

    public void onClientTick() {
        syncConfigDefaultsIfNeeded();
        Minecraft mc = Minecraft.getInstance();
        LocalPlayer player = mc.player;
        ClientLevel level = mc.level;
        if (player == null || level == null || !isTrackingActive()) {
            return;
        }

        if (isSurvivalMode(mc)) {
            if (!wasInSurvivalMode) {
                resetTransientState();
                wasInSurvivalMode = true;
                debugChat("Paused tracking in Survival mode (plot).");
            }
            snapshotInventoryBaseline();
            return;
        }
        if (wasInSurvivalMode) {
            resetTransientState();
            snapshotInventoryBaseline();
            debugChat("Resumed tracking (exited Survival mode).");
        }

        long now = System.currentTimeMillis();

        if (mc.options.keyDrop.isDown()) {
            lastSelfDropMs = now;
        }

        if (mc.gui.screen() == null && isInteractKeyDown(mc)) {
            lastInteractPickupMs = now;
        }

        if (player.isUsingItem()) {
            recordConsumableUseIfApplicable(player.getUseItem(), now);
        }

        if (!isContainerOpen(mc, player) && (player.swinging || player.swingTime > 0
                || (player.isUsingItem() && !isConsumableOrFood(player.getUseItem()))
                || mc.options.keyAttack.isDown() || isAnyCombatSkillKeyDown(mc))) {
            lastCombatActionMs = now;
            if (mc.crosshairPickEntity instanceof LivingEntity target && isTrackableMob(target)) {
                engageMob(level, target, now);
            }
        }

        scanNearbyMobs(level, player, now);
        updateEngagedMobsAndDeaths(level, now);
        processWorldItemDrops(level, player, now);
        processInventoryDrops(mc, player, now);
        pruneExpiredState(now);

        if (summaryDirty && now - lastSummaryFlushMs >= 2000L) {
            flushSummariesNow();
        }
    }

    private void scanNearbyMobs(ClientLevel level, LocalPlayer player, long now) {
        AABB box = player.getBoundingBox().inflate(20.0);
        AABB projectileBox = player.getBoundingBox().inflate(28.0);
        boolean recentCombat = (now - lastCombatActionMs <= COMBAT_ACTION_WINDOW_MS);
        FloorInfo floor = resolveFloor(level);

        List<Vec3> activePlayerProjectiles = collectPlayerProjectilePositions(level, player, projectileBox, now);

        for (LivingEntity living : level.getEntitiesOfClass(LivingEntity.class, box, this::isTrackableMob)) {
            int id = living.getId();
            float health = living.getHealth();
            boolean dyingNow = isEntityDeadOrDying(living);
            String mobId = BuiltInRegistries.ENTITY_TYPE.getKey(living.getType()).toString();
            MobSnapshot prev = nearbyMobSnapshots.get(id);
            boolean wasAlive = prev != null && !prev.dying && prev.lastHealth > 0.0f;
            ResolvedName resolved = dyingNow && prev != null && !prev.mobName.isBlank()
                    ? new ResolvedName(prev.mobName, prev.hasLabelName)
                    : resolveMobNameInfo(level, living);
            boolean elite = resolveMobElite(level, living, resolved.name());
            boolean effectiveElite = elite || (prev != null && prev.elite);
            String name = normalizeMobName(resolved.name(), mobId, effectiveElite, resolved.fromLabel());
            boolean npcOrPet = (prev != null && prev.npcOrPet) || isNpcOrPlayerPet(level, living, mobId, name);

            boolean tookDamage = living.hurtTime > 0 || (prev != null && health < prev.lastHealth - 0.01f);
            boolean hitByPlayerProjectile = tookDamage && hasProjectileNearMob(living, activePlayerProjectiles);

            if (prev == null) {
                prev = new MobSnapshot(id, floor.floorNumber(), floor.floorName(), name, resolved.fromLabel(),
                        mobId, elite, living.position(), health, dyingNow, npcOrPet, now);
                nearbyMobSnapshots.put(id, prev);
            } else {
                if (!dyingNow && !name.isBlank() && (resolved.fromLabel() || !prev.hasLabelName)) {
                    prev.mobName = name;
                    if (resolved.fromLabel()) {
                        prev.hasLabelName = true;
                    }
                }
                if (elite) {
                    prev.elite = true;
                }
                if (npcOrPet) {
                    prev.npcOrPet = true;
                }
                prev.floorNumber = floor.floorNumber();
                prev.floorName = floor.floorName();
                prev.lastPos = living.position();
                prev.lastHealth = health;
                prev.dying = prev.dying || dyingNow;
                prev.lastSeenAtMs = now;
            }

            if (prev.npcOrPet) {
                engagedMobs.remove(id);
                continue;
            }

            if (!prev.seenLogged
                    && (now - prev.firstSeenAtMs >= 1000L)
                    && isRecordableSeenMob(level, living, mobId, prev.mobName)) {
                prev.seenLogged = true;
                recordMobSeenIfNew(prev.floorNumber, prev.floorName, prev.mobName, mobId, prev.elite, prev.lastPos);
            }

            if (tookDamage) {
                prev.lastHurtAtMs = now;
                boolean likelyHit = hitByPlayerProjectile
                        || (recentCombat && isLikelyPlayerStrike(level, player, living));
                if (likelyHit) {
                    engageMob(level, living, now);
                }
            }

            if (dyingNow && !engagedMobs.containsKey(id)) {
                boolean freshOneShot = wasAlive || tookDamage || (living.deathTime > 0 && living.deathTime <= 10);
                boolean recentHurt = (now - prev.lastHurtAtMs <= 4000L) || freshOneShot;
                boolean likelyHit = hitByPlayerProjectile
                        || (recentCombat && isLikelyPlayerStrike(level, player, living));
                if (recentHurt && likelyHit) {
                    EngagedMob killerTarget = new EngagedMob(id, floor.floorNumber(), floor.floorName(),
                            prev.mobName, prev.hasLabelName, mobId, prev.elite, living.position(), health, living.hurtTime, now);
                    engagedMobs.put(id, killerTarget);
                    recordMobKill(killerTarget, now);
                } else if (recentCombat && living.distanceToSqr(player) <= UNCREDITED_DEATH_AMBIGUITY_RADIUS_SQ) {
                    recordUncreditedNearbyDeath(id, prev.mobName, mobId, prev.elite, now);
                }
            }
        }
    }

    private boolean isLikelyPlayerStrike(ClientLevel level, LocalPlayer self, LivingEntity mob) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.crosshairPickEntity == mob) {
            return true;
        }
        Vec3 eye = self.getEyePosition();
        Vec3 toMob = mob.getBoundingBox().getCenter().subtract(eye);
        double dist = toMob.length();
        if (dist > MAX_PLAYER_STRIKE_DISTANCE || dist < 0.01) {
            return false;
        }
        return !hasCloserPlayer(level, self, mob);
    }

    private boolean hasCloserPlayer(ClientLevel level, LocalPlayer self, LivingEntity mob) {
        double selfDistSq = mob.distanceToSqr(self);
        for (Player other : level.players()) {
            if (other != self && other.distanceToSqr(mob) < selfDistSq) {
                return true;
            }
        }
        return false;
    }

    private void updateEngagedMobsAndDeaths(ClientLevel level, long now) {
        long timeoutMs = ClientConfig.KILL_ENGAGEMENT_TIMEOUT_MS.get();
        Iterator<Map.Entry<Integer, EngagedMob>> it = engagedMobs.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<Integer, EngagedMob> mapEntry = it.next();
            EngagedMob engaged = mapEntry.getValue();
            Entity entity = level.getEntity(engaged.entityId);
            if (!(entity instanceof LivingEntity living)) {
                if (now - engaged.lastHitTimeMs > timeoutMs) {
                    it.remove();
                }
                continue;
            }

            engaged.lastPos = living.position();
            engaged.lastHealth = living.getHealth();
            engaged.lastHurtTime = living.hurtTime;

            boolean dyingNow = isEntityDeadOrDying(living);
            if (resolveMobElite(level, living, engaged.mobName)) {
                engaged.elite = true;
            }
            if (!dyingNow) {
                ResolvedName refreshed = resolveMobNameInfo(level, living);
                boolean refreshedElite = engaged.elite || resolveMobElite(level, living, refreshed.name());
                if (refreshedElite) {
                    engaged.elite = true;
                }
                String normalized = normalizeMobName(refreshed.name(), engaged.mobId, refreshedElite, refreshed.fromLabel());
                if (!normalized.isBlank() && (refreshed.fromLabel() || !engaged.hasLabelName)) {
                    engaged.mobName = normalized;
                    if (refreshed.fromLabel()) {
                        engaged.hasLabelName = true;
                    }
                }
            }

            if (!engaged.killRecorded && dyingNow) {
                recordMobKill(engaged, now);
            }

            if (now - engaged.lastHitTimeMs > timeoutMs) {
                it.remove();
            }
        }
    }

    private void processWorldItemDrops(ClientLevel level, LocalPlayer player, long now) {
        boolean recordWorldDrops = ClientConfig.TRACK_WORLD_DROPS.get();
        double maxRadiusSq = ClientConfig.WORLD_DROP_RADIUS.get() * ClientConfig.WORLD_DROP_RADIUS.get();

        AABB scanBox = player.getBoundingBox().inflate(ClientConfig.WORLD_DROP_RADIUS.get() + 12.0);
        for (ItemEntity itemEntity : level.getEntitiesOfClass(ItemEntity.class, scanBox)) {
            worldItems.computeIfAbsent(itemEntity.getId(), id -> new TrackedWorldItem(id, now));
        }

        Iterator<Map.Entry<Integer, TrackedWorldItem>> it = worldItems.entrySet().iterator();
        while (it.hasNext()) {
            TrackedWorldItem tracked = it.next().getValue();
            Entity entity = level.getEntity(tracked.entityId);
            if (tracked.processed) {
                if (entity instanceof ItemEntity liveItem) {
                    ItemStack liveStack = liveItem.getItem();
                    if (!liveStack.isEmpty() && liveStack.getCount() != tracked.count) {
                        tracked.count = liveStack.getCount();
                    }
                } else if (now - tracked.seenAtMs > 2000L) {
                    it.remove();
                    continue;
                }
                if (now - tracked.seenAtMs > WORLD_ITEM_CACHE_MS) {
                    it.remove();
                }
                continue;
            }
            if (!(entity instanceof ItemEntity itemEntity)) {
                if (now - tracked.seenAtMs > 2000L) {
                    it.remove();
                }
                continue;
            }
            ItemStack stack = itemEntity.getItem();
            if (stack.isEmpty()) {
                continue;
            }

            tracked.processed = true;
            tracked.signature = ItemSignature.of(stack);
            tracked.count = stack.getCount();
            if (!recordWorldDrops) {
                continue;
            }
            tracked.itemInfo = extractItemInfo(stack);

            if (isLikelyPlayerSelfDrop(itemEntity, player, now)) {
                debugChat("Ignored self-dropped item: " + tracked.signature.displayName());
                continue;
            }

            KillWindow matched = findClosestKillWindow(itemEntity.position(), maxRadiusSq, now);
            if (matched == null) {
                matched = promotePendingDespawnNear(itemEntity.position(), maxRadiusSq, now);
            }
            if (matched != null) {
                List<String> ambiguousCandidates = collectAmbiguousWorldCandidates(itemEntity.position(), matched, maxRadiusSq);
                if (!ambiguousCandidates.isEmpty()) {
                    debugChat("Skipped ambiguous world drop (" + String.join(", ", ambiguousCandidates) + "): "
                            + tracked.signature.displayName() + " x" + tracked.count);
                    continue;
                }
                if (isSuppressedByInteractPickup(Minecraft.getInstance(), matched, now)
                        && itemEntity.distanceToSqr(player) <= 25.0) {
                    debugChat("Ignored E-interact world pickup: " + tracked.signature.displayName());
                    continue;
                }
                if (isSuppressedByChestWorldDrop(itemEntity.position(), matched, now)) {
                    debugChat("Ignored chest world item: " + tracked.signature.displayName());
                    continue;
                }
                if (isSuppressedByConsumableUse(tracked.signature.itemId(), now)
                        && itemEntity.distanceToSqr(player) <= 25.0) {
                    debugChat("Ignored consumable/eat remainder world item: " + tracked.signature.displayName());
                    continue;
                }
                tracked.attributedToKill = true;
                recordDropEvent(matched.floorNumber, matched.floorName, matched.mobName, matched.mobId,
                        matched.elite, tracked.itemInfo, tracked.count, "WORLD_DROP");
            } else {
                debugChat("Ignored world item (no kill within " + ClientConfig.DROP_ATTRIBUTION_WINDOW_MS.get()
                        + "ms / " + ClientConfig.WORLD_DROP_RADIUS.get() + "m): " + tracked.signature.displayName());
            }
        }
    }

    private void processInventoryDrops(Minecraft mc, LocalPlayer player, long now) {
        if (!ClientConfig.TRACK_INVENTORY_DROPS.get()) {
            return;
        }
        AbstractContainerMenu currentMenu = player.containerMenu;
        boolean externalOpenNow = (currentMenu != player.inventoryMenu) || isExternalContainerScreen(mc, mc.gui.screen());
        // Pause drop attribution while an external container (chest/shop/crafting/storage) is open
        // and briefly after closing it so delayed server slot sync packets never register as mob drops.
        // Personal inventory & SAO Tab screens keep containerMenu == inventoryMenu so drops are never swallowed.
        if (externalOpenNow) {
            List<ItemStack> trackedStacks = collectTrackedPlayerStacks(player);
            Map<ItemSignature, Integer> currentOpen = countBySignature(trackedStacks);
            if (inventoryInitialized && ClientConfig.DEBUG_LOGGING.get()) {
                String screenDesc = mc.gui.screen() == null ? "menu" : mc.gui.screen().getClass().getSimpleName();
                for (Map.Entry<ItemSignature, Integer> entry : currentOpen.entrySet()) {
                    int gained = entry.getValue() - lastInventoryCounts.getOrDefault(entry.getKey(), 0);
                    if (gained > 0) {
                        debugChat("Ignored inventory gain (container/screen open: " + screenDesc + "): "
                                + entry.getKey().displayName() + " x" + gained);
                    }
                }
            }
            lastObservedMenu = currentMenu;
            externalContainerWasOpen = true;
            lastChestInteractMs = now;
            pendingInventoryDrops.clear();
            lastInventoryCounts = currentOpen;
            lastInventoryCountsByName = countByName(trackedStacks);
            inventoryInitialized = true;
            return;
        }

        List<ItemStack> trackedStacks = collectTrackedPlayerStacks(player);
        Map<ItemSignature, Integer> current = countBySignature(trackedStacks);
        Map<NameKey, Integer> currentByName = countByName(trackedStacks);

        boolean initialSyncBurst = lastInventoryCounts.isEmpty() && !current.isEmpty()
                && (player.tickCount <= 60 || current.size() >= 4);
        if (!inventoryInitialized || initialSyncBurst || currentMenu != lastObservedMenu || externalContainerWasOpen) {
            if (externalContainerWasOpen || (lastObservedMenu != null && lastObservedMenu != player.inventoryMenu)) {
                lastExternalContainerClosedMs = now;
            }
            externalContainerWasOpen = false;
            lastObservedMenu = currentMenu;
            pendingInventoryDrops.clear();
            lastInventoryCounts = current;
            lastInventoryCountsByName = currentByName;
            inventoryInitialized = true;
            return;
        }

        Map<ItemSignature, ItemStack> sampleStacks = sampleBySignature(trackedStacks);
        for (Map.Entry<ItemSignature, Integer> entry : current.entrySet()) {
            ItemSignature sig = entry.getKey();
            int prevCount = lastInventoryCounts.getOrDefault(sig, 0);
            int gained = entry.getValue() - prevCount;
            if (gained <= 0) {
                continue;
            }

            ItemStack sample = sampleStacks.getOrDefault(sig, ItemStack.EMPTY);
            // Guard against durability, freshness timers, or custom NBT updates on existing stacks
            NameKey nameKey = new NameKey(sig.itemId(), sig.displayName());
            int prevByName = lastInventoryCountsByName.getOrDefault(nameKey, 0);
            int currByName = currentByName.getOrDefault(nameKey, 0);
            int nameGained = currByName - prevByName;
            if (nameGained <= 0) {
                continue;
            }
            gained = Math.min(gained, nameGained);

            int remainingGained = subtractRecentWorldPickups(sig, gained);
            if (remainingGained <= 0) {
                debugChat("Inventory gain consumed by recent world pickup: " + sig.displayName() + " x" + gained);
                continue;
            }

            if (isSuppressedByInventoryUiInteract(now)) {
                debugChat("Ignored inventory UI item move/unequip: " + sig.displayName() + " x" + remainingGained);
                continue;
            }
            if (isSuppressedByConsumableUse(sig.itemId(), now)) {
                debugChat("Ignored consumable/eat remainder: " + sig.displayName() + " x" + remainingGained);
                continue;
            }

            DropStats.ItemInfo itemInfo = sample.isEmpty()
                    ? new DropStats.ItemInfo(sig.itemId(), sig.displayName(), "", "", "")
                    : extractItemInfo(sample);
            boolean interactDownNow = mc.gui.screen() == null && isInteractKeyDown(mc);
            pendingInventoryDrops.add(new PendingInventoryDrop(sig, itemInfo, remainingGained, now, interactDownNow));
        }
        flushPendingInventoryDrops(now);
        lastInventoryCounts = current;
        lastInventoryCountsByName = currentByName;
    }

    private static boolean isContainerOpen(Minecraft mc, LocalPlayer player) {
        return player.containerMenu != player.inventoryMenu || isExternalContainerScreen(mc, mc.gui.screen());
    }

    private static boolean isExternalContainerScreen(Minecraft mc, Screen screen) {
        if (screen == null
                || screen instanceof InventoryScreen
                || screen instanceof CreativeModeInventoryScreen
                || screen instanceof ChatScreen
                || screen instanceof PauseScreen) {
            return false;
        }
        if (screen instanceof AbstractContainerScreen<?> containerScreen && mc.player != null) {
            if (containerScreen.getMenu() != mc.player.inventoryMenu) {
                return true;
            }
        }
        String title = stripFormatting(EnglishTextResolver.toEnglishString(screen.getTitle())).toLowerCase(Locale.ROOT);
        if (!title.isBlank() && CONTAINER_NAME_PATTERN.matcher(title).find()) {
            return true;
        }
        String className = screen.getClass().getSimpleName().toLowerCase(Locale.ROOT);
        return !className.isBlank() && CONTAINER_NAME_PATTERN.matcher(className).find();
    }

    private void checkBlockForContainerInteract(ClientLevel level, BlockPos pos, long now) {
        if (isContainerOrLootBlock(level, pos)) {
            lastChestInteractMs = now;
            lastChestInteractPos = Vec3.atCenterOf(pos);
        }
    }

    private static boolean isContainerOrLootBlock(ClientLevel level, BlockPos pos) {
        if (level == null || pos == null) {
            return false;
        }
        BlockEntity be = level.getBlockEntity(pos);
        if (be instanceof Container || be instanceof LidBlockEntity) {
            return true;
        }
        if (be != null && CONTAINER_NAME_PATTERN.matcher(be.getClass().getSimpleName()).find()) {
            return true;
        }
        Block block = level.getBlockState(pos).getBlock();
        if (block instanceof AbstractChestBlock<?>
                || block instanceof BarrelBlock
                || block instanceof ShulkerBoxBlock
                || block instanceof HopperBlock
                || block instanceof DispenserBlock) {
            return true;
        }
        String blockId = BuiltInRegistries.BLOCK.getKey(block).toString();
        return CONTAINER_NAME_PATTERN.matcher(blockId).find();
    }

    private static boolean isContainerSoundId(String id) {
        String lower = id.toLowerCase(Locale.ROOT);
        return lower.contains("chest.open")
                || lower.contains("chest.close")
                || lower.contains("ender_chest")
                || lower.contains("barrel.open")
                || lower.contains("barrel.close")
                || lower.contains("shulker_box.open")
                || lower.contains("shulker_box.close")
                || lower.contains("drawer")
                || lower.contains("cabinet")
                || lower.contains("jackal_tomb/open")
                || lower.contains("knot_open")
                || lower.contains("rootlock_open");
    }

    private boolean isSuppressedByChestOrContainer(KillWindow matched, long checkTimeMs) {
        if (checkTimeMs >= lastChestInteractMs - 100L
                && checkTimeMs - lastChestInteractMs <= CHEST_INTERACT_SUPPRESS_MS
                && lastChestInteractMs >= matched.killedAtMs - 250L) {
            return true;
        }
        return checkTimeMs >= lastExternalContainerClosedMs - 100L
                && checkTimeMs - lastExternalContainerClosedMs <= CONTAINER_CLOSE_COOLDOWN_MS
                && lastExternalContainerClosedMs >= matched.killedAtMs - 250L;
    }

    private boolean isSuppressedByChestWorldDrop(Vec3 itemPos, KillWindow matched, long now) {
        if (now - lastChestInteractMs > CHEST_INTERACT_SUPPRESS_MS || lastChestInteractPos == null) {
            return false;
        }
        if (itemPos.distanceToSqr(lastChestInteractPos) > 25.0) {
            return false;
        }
        return matched == null || lastChestInteractMs >= matched.killedAtMs - 250L;
    }

    private List<KeyMapping> getCombatKeys(Minecraft mc) {
        if (!combatKeysSearched) {
            combatKeysSearched = true;
            for (KeyMapping mapping : mc.options.keyMappings) {
                if (SAO_COMBAT_KEY_NAMES.contains(mapping.getName())) {
                    cachedCombatKeys.add(mapping);
                }
            }
        }
        return cachedCombatKeys;
    }

    private boolean isAnyCombatSkillKeyDown(Minecraft mc) {
        for (KeyMapping mapping : getCombatKeys(mc)) {
            if (mapping.isDown()) {
                return true;
            }
        }
        return false;
    }

    private boolean isCombatKeyEvent(Minecraft mc, InputEvent.Key event) {
        if (mc.options.keyAttack.matches(event.getKeyEvent())) {
            return true;
        }
        for (KeyMapping mapping : getCombatKeys(mc)) {
            if (mapping.matches(event.getKeyEvent())) {
                return true;
            }
        }
        return false;
    }

    private boolean isCombatMouseEvent(Minecraft mc, int button) {
        InputConstants.Key mouseKey = InputConstants.Type.MOUSE.getOrCreate(button);
        if (mc.options.keyAttack.matches(mouseKey)) {
            return true;
        }
        for (KeyMapping mapping : getCombatKeys(mc)) {
            if (mapping.matches(mouseKey)) {
                return true;
            }
        }
        return false;
    }

    private List<Vec3> collectRecentProjectilePositions(long now) {
        List<Vec3> positions = new ArrayList<>();
        Iterator<Map.Entry<Integer, Long>> it = recentPlayerProjectileAtMs.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<Integer, Long> entry = it.next();
            if (now - entry.getValue() > 600L) {
                it.remove();
                recentPlayerProjectilePos.remove(entry.getKey());
            } else {
                Vec3 pos = recentPlayerProjectilePos.get(entry.getKey());
                if (pos != null) {
                    positions.add(pos);
                }
            }
        }
        return positions;
    }

    private List<Vec3> collectPlayerProjectilePositions(ClientLevel level, LocalPlayer player, AABB box, long now) {
        List<Vec3> positions = collectRecentProjectilePositions(now);
        for (Projectile proj : level.getEntitiesOfClass(Projectile.class, box)) {
            Entity owner = proj.getOwner();
            if (owner != null && owner.getUUID().equals(player.getUUID())) {
                positions.add(proj.position());
                recentPlayerProjectilePos.put(proj.getId(), proj.position());
                recentPlayerProjectileAtMs.put(proj.getId(), now);
            }
        }
        return positions;
    }

    private static boolean hasProjectileNearMob(LivingEntity mob, List<Vec3> projectilePositions) {
        if (projectilePositions.isEmpty()) {
            return false;
        }
        AABB expanded = mob.getBoundingBox().inflate(3.5);
        for (Vec3 pos : projectilePositions) {
            if (expanded.contains(pos)) {
                return true;
            }
        }
        return false;
    }

    private KeyMapping getInteractKey(Minecraft mc) {
        if (!interactKeySearched) {
            interactKeySearched = true;
            for (KeyMapping mapping : mc.options.keyMappings) {
                if (SAO_INTERACT_KEY_NAME.equals(mapping.getName())) {
                    cachedInteractKey = mapping;
                    break;
                }
            }
        }
        return cachedInteractKey;
    }

    private boolean isInteractKeyDown(Minecraft mc) {
        KeyMapping interactKey = getInteractKey(mc);
        if (interactKey != null) {
            return interactKey.isDown();
        }
        return mc.options.keyInventory.isDown();
    }

    private boolean isSuppressedByInteractPickup(Minecraft mc, KillWindow matched, long checkTimeMs) {
        if (mc.gui.screen() == null && isInteractKeyDown(mc)) {
            return true;
        }
        return checkTimeMs >= lastInteractPickupMs - 100L
                && checkTimeMs - lastInteractPickupMs <= INTERACT_PICKUP_SUPPRESS_MS
                && lastInteractPickupMs >= matched.killedAtMs - 100L;
    }

    private boolean isSuppressedByInteractPickupAtTime(PendingInventoryDrop pending, KillWindow matched) {
        if (pending.interactKeyDownAtDetect) {
            return true;
        }
        return pending.detectedAtMs >= lastInteractPickupMs - 100L
                && pending.detectedAtMs - lastInteractPickupMs <= INTERACT_PICKUP_SUPPRESS_MS
                && lastInteractPickupMs >= matched.killedAtMs - 100L;
    }

    private boolean isSuppressedByInventoryUiInteract(long now) {
        return now - lastInventoryUiInteractMs <= INVENTORY_UI_INTERACT_SUPPRESS_MS;
    }

    private static boolean isConsumableOrFood(ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return false;
        }
        if (stack.has(DataComponents.FOOD)
                || stack.has(DataComponents.CONSUMABLE)
                || stack.has(DataComponents.USE_REMAINDER)) {
            return true;
        }
        ItemUseAnimation anim = stack.getUseAnimation();
        return anim == ItemUseAnimation.EAT || anim == ItemUseAnimation.DRINK;
    }

    private boolean recordConsumableUseIfApplicable(ItemStack stack, long now) {
        if (!isConsumableOrFood(stack)) {
            return false;
        }
        lastConsumableUseMs = now;
        UseRemainder remainder = stack.get(DataComponents.USE_REMAINDER);
        if (remainder != null) {
            ItemStack remStack = remainder.convertInto().create();
            if (!remStack.isEmpty()) {
                String remId = BuiltInRegistries.ITEM.getKey(remStack.getItem()).toString();
                recentUseRemainders.put(remId, now);
            }
        }
        return true;
    }

    private boolean isSuppressedByConsumableUse(String itemId, long now) {
        if (now - lastConsumableUseMs > CONSUMABLE_REMAINDER_SUPPRESS_MS) {
            return false;
        }
        if (itemId == null || itemId.isBlank()) {
            return false;
        }
        if (COMMON_CONSUMABLE_REMAINDER_IDS.contains(itemId)) {
            return true;
        }
        Long recordedAt = recentUseRemainders.get(itemId);
        return recordedAt != null && (now - recordedAt <= CONSUMABLE_REMAINDER_SUPPRESS_MS);
    }

    private boolean hasRecentKillNear(Vec3 pos, double maxDistSq, long maxAgeMs, long now, String soundEntityHint) {
        for (KillWindow kw : activeKillWindows) {
            if (now - kw.killedAtMs <= maxAgeMs && kw.deathPos.distanceToSqr(pos) <= maxDistSq) {
                if (soundEntityHint == null || doesSoundHintMatchMob(soundEntityHint, kw.mobId, kw.mobName)) {
                    return true;
                }
            }
        }
        return false;
    }

    private boolean isSuppressedByChestOrContainerRaw(long checkTimeMs) {
        if (checkTimeMs >= lastChestInteractMs - 100L
                && checkTimeMs - lastChestInteractMs <= CHEST_INTERACT_SUPPRESS_MS) {
            return true;
        }
        return checkTimeMs >= lastExternalContainerClosedMs - 100L
                && checkTimeMs - lastExternalContainerClosedMs <= CONTAINER_CLOSE_COOLDOWN_MS;
    }

    private boolean isSuppressedByInteractPickupRaw(PendingInventoryDrop pending) {
        if (pending.interactKeyDownAtDetect) {
            return true;
        }
        return pending.detectedAtMs >= lastInteractPickupMs - 100L
                && pending.detectedAtMs - lastInteractPickupMs <= INTERACT_PICKUP_SUPPRESS_MS;
    }

    private int consumePendingInventoryDrop(ItemSignature sig, int count) {
        int remaining = count;
        Iterator<PendingInventoryDrop> it = pendingInventoryDrops.iterator();
        while (it.hasNext() && remaining > 0) {
            PendingInventoryDrop pending = it.next();
            if (Objects.equals(pending.signature, sig)) {
                int used = Math.min(remaining, pending.remainingCount);
                remaining -= used;
                pending.remainingCount -= used;
                if (pending.remainingCount <= 0) {
                    it.remove();
                }
            }
        }
        if (remaining > 0) {
            Iterator<PendingInventoryDrop> fallbackIt = pendingInventoryDrops.iterator();
            while (fallbackIt.hasNext() && remaining > 0) {
                PendingInventoryDrop pending = fallbackIt.next();
                if (isSameItemIdentity(pending.signature, sig)) {
                    int used = Math.min(remaining, pending.remainingCount);
                    remaining -= used;
                    pending.remainingCount -= used;
                    if (pending.remainingCount <= 0) {
                        fallbackIt.remove();
                    }
                }
            }
        }
        return remaining;
    }

    private void flushPendingInventoryDrops(long now) {
        Iterator<PendingInventoryDrop> it = pendingInventoryDrops.iterator();
        while (it.hasNext()) {
            PendingInventoryDrop pending = it.next();
            long ageMs = now - pending.detectedAtMs;
            if (ageMs < INVENTORY_SETTLE_MS) {
                continue;
            }

            KillWindow matched = findBestInventoryKillWindow(pending.detectedAtMs);
            boolean hasFreshPastKill = matched != null
                    && matched.killedAtMs <= pending.detectedAtMs
                    && (pending.detectedAtMs - matched.killedAtMs <= FRESH_KILL_MATCH_MS)
                    && (now - matched.killedAtMs >= INVENTORY_SETTLE_MS);
            if (!hasFreshPastKill && ageMs < PRE_KILL_INVENTORY_BUFFER_MS) {
                continue;
            }

            it.remove();
            if (pending.remainingCount <= 0) {
                continue;
            }

            if (matched == null) {
                if (isSuppressedByChestOrContainerRaw(pending.detectedAtMs)) {
                    debugChat("Ignored chest/container item: " + pending.signature.displayName() + " x" + pending.remainingCount);
                    continue;
                }
                if (isSuppressedByInteractPickupRaw(pending)) {
                    debugChat("Ignored E-interact pickup: " + pending.signature.displayName() + " x" + pending.remainingCount);
                    continue;
                }
                matched = promoteMostRecentPendingDespawn(pending.detectedAtMs);
            }
            if (matched == null) {
                debugChat("Ignored inventory gain (no recent kill within " + ClientConfig.INVENTORY_DROP_ATTRIBUTION_WINDOW_MS.get()
                        + "ms): " + pending.signature.displayName() + " x" + pending.remainingCount);
                continue;
            }

            if (isSuppressedByChestOrContainer(matched, pending.detectedAtMs)) {
                debugChat("Ignored chest/container item: " + pending.signature.displayName() + " x" + pending.remainingCount);
                continue;
            }
            if (isSuppressedByInteractPickupAtTime(pending, matched)) {
                debugChat("Ignored E-interact pickup: " + pending.signature.displayName() + " x" + pending.remainingCount);
                continue;
            }

            List<String> ambiguousCandidates = collectAmbiguousInventoryCandidates(matched, pending.detectedAtMs, now);
            if (!ambiguousCandidates.isEmpty()) {
                debugChat("Skipped ambiguous inventory drop (" + String.join(", ", ambiguousCandidates) + "): "
                        + pending.signature.displayName() + " x" + pending.remainingCount);
                continue;
            }

            matched.markInventoryDropReceived(pending.detectedAtMs);
            recordDropEvent(matched.floorNumber, matched.floorName,
                    matched.mobName, matched.mobId, matched.elite,
                    pending.itemInfo, pending.remainingCount, "INVENTORY");
        }
    }

    private static boolean isSameItemIdentity(ItemSignature a, ItemSignature b) {
        return a != null && b != null
                && Objects.equals(a.itemId(), b.itemId())
                && Objects.equals(a.displayName(), b.displayName());
    }

    private int subtractRecentWorldPickups(ItemSignature sig, int gained) {
        int remaining = gained;
        Iterator<RecentWorldPickup> it = recentWorldPickups.iterator();
        while (it.hasNext() && remaining > 0) {
            RecentWorldPickup pickup = it.next();
            if (Objects.equals(pickup.signature, sig)) {
                int used = Math.min(remaining, pickup.remainingCount);
                remaining -= used;
                pickup.remainingCount -= used;
                if (pickup.remainingCount <= 0) {
                    it.remove();
                }
            }
        }
        if (remaining > 0) {
            Iterator<RecentWorldPickup> fallbackIt = recentWorldPickups.iterator();
            while (fallbackIt.hasNext() && remaining > 0) {
                RecentWorldPickup pickup = fallbackIt.next();
                if (isSameItemIdentity(pickup.signature, sig)) {
                    int used = Math.min(remaining, pickup.remainingCount);
                    remaining -= used;
                    pickup.remainingCount -= used;
                    if (pickup.remainingCount <= 0) {
                        fallbackIt.remove();
                    }
                }
            }
        }
        return remaining;
    }

    private void engageMob(ClientLevel level, LivingEntity living, long now) {
        FloorInfo floor = resolveFloor(level);
        MobSnapshot snap = nearbyMobSnapshots.get(living.getId());
        if (snap != null && snap.npcOrPet) {
            return;
        }
        boolean dyingNow = isEntityDeadOrDying(living);
        ResolvedName resolved = dyingNow && snap != null && !snap.mobName.isBlank()
                ? new ResolvedName(snap.mobName, snap.hasLabelName)
                : resolveMobNameInfo(level, living);
        if (!resolved.fromLabel() && snap != null && snap.hasLabelName && !snap.mobName.isBlank()) {
            resolved = new ResolvedName(snap.mobName, true);
        }
        String mobId = BuiltInRegistries.ENTITY_TYPE.getKey(living.getType()).toString();
        boolean elite = resolveMobElite(level, living, resolved.name()) || (snap != null && snap.elite);
        String mobName = normalizeMobName(resolved.name(), mobId, elite, resolved.fromLabel());
        boolean fromLabel = resolved.fromLabel();
        if (isNpcOrPlayerPet(level, living, mobId, mobName)) {
            return;
        }
        engagedMobs.compute(living.getId(), (id, existing) -> {
            if (existing == null) {
                return new EngagedMob(id, floor.floorNumber(), floor.floorName(), mobName, fromLabel, mobId,
                        elite, living.position(), living.getHealth(), living.hurtTime, now);
            }
            if (!dyingNow && !mobName.isBlank() && (fromLabel || !existing.hasLabelName)) {
                existing.mobName = mobName;
                if (fromLabel) {
                    existing.hasLabelName = true;
                }
            }
            if (elite) {
                existing.elite = true;
            }
            existing.floorNumber = floor.floorNumber();
            existing.floorName = floor.floorName();
            existing.lastPos = living.position();
            existing.lastHealth = living.getHealth();
            existing.lastHurtTime = living.hurtTime;
            existing.lastHitTimeMs = now;
            return existing;
        });
    }

    private void recordMobSeenIfNew(int floorNumber, String floorName, String mobName,
                                      String mobId, boolean elite, Vec3 pos) {
        if (!ClientConfig.TRACK_SEEN_MOBS.get()) {
            return;
        }
        String playerName = getLocalPlayerName();
        DropStats.RawEvent event = stats.recordSeenIfNew(playerName, floorNumber, floorName, mobName, mobId, elite);
        if (event != null) {
            CommunitySync.schedulePush(stats);
            debugChat("Seen mob [" + floorName + (elite ? " | ELITE" : "") + "]: " + mobName);
        }
    }

    private static boolean isRecordableSeenMob(ClientLevel level, LivingEntity living, String mobId, String mobName) {
        if (!ClientConfig.TRACK_SEEN_MOBS.get() || living == null) {
            return false;
        }
        if (!isTrackableEntityType(living)) {
            return false;
        }
        if (!living.isAlive() || living.isDeadOrDying() || living.getHealth() <= 0.0f
                || living.isInvulnerable() || !living.isAttackable()) {
            return false;
        }
        if (mobName == null || mobName.isBlank() || "Unknown Mob".equals(mobName)) {
            return false;
        }
        return !isNpcOrPlayerPet(level, living, mobId, mobName);
    }

    private static boolean isNpcOrPlayerPet(ClientLevel level, LivingEntity living, String mobId, String mobName) {
        if (living instanceof OwnableEntity ownable
                && (ownable.getOwnerReference() != null || ownable.getOwner() != null)) {
            return true;
        }
        if (mobId != null && NPC_OR_PET_ID_PATTERN.matcher(mobId).find()) {
            return true;
        }
        if (mobName != null && !mobName.isBlank()) {
            String trimmed = mobName.trim();
            if (PET_TAG_PATTERN.matcher(trimmed).find() || NPC_NAME_PATTERN.matcher(trimmed).matches()) {
                return true;
            }
        }
        if (living != null && living.hasCustomName() && living.getCustomName() != null) {
            String custom = stripFormatting(EnglishTextResolver.toEnglishString(living.getCustomName()));
            if (PET_TAG_PATTERN.matcher(custom).find() || NPC_NAME_PATTERN.matcher(custom.trim()).matches()) {
                return true;
            }
        }
        if (living != null) {
            for (Entity passenger : living.getPassengers()) {
                String raw = readEntityLabelText(passenger);
                if (raw != null && !raw.isBlank()) {
                    String clean = stripFormatting(raw);
                    if (PET_TAG_PATTERN.matcher(clean).find() || NPC_NAME_PATTERN.matcher(clean.trim()).matches()) {
                        return true;
                    }
                }
            }
        }
        if (level != null && living != null) {
            AABB above = living.getBoundingBox().inflate(1.2, 2.8, 1.2);
            for (Entity candidate : level.getEntities(living, above)) {
                if (!isHologramOwnedByMob(level, living, candidate)) {
                    continue;
                }
                String raw = readEntityLabelText(candidate);
                if (raw != null && !raw.isBlank()) {
                    String clean = stripFormatting(raw);
                    if (PET_TAG_PATTERN.matcher(clean).find() || NPC_NAME_PATTERN.matcher(clean.trim()).matches()) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private static boolean isTrackableEntityType(LivingEntity living) {
        if (living instanceof Player
                || living instanceof ArmorStand
                || living instanceof Avatar
                || living instanceof AbstractVillager) {
            return false;
        }
        if (living instanceof TamableAnimal tame && tame.isTame()) {
            return false;
        }
        if (living instanceof AbstractHorse horse && horse.isTamed()) {
            return false;
        }
        if (!ClientConfig.TRACK_NON_HOSTILE_MOBS.get()
                && (living instanceof Animal
                        || living instanceof AbstractHorse
                        || living instanceof AmbientCreature
                        || living instanceof WaterAnimal)) {
            return false;
        }
        return true;
    }

    private void recordMobKill(EngagedMob mob, long now) {
        mob.killRecorded = true;
        recordMobSeenIfNew(mob.floorNumber, mob.floorName, mob.mobName, mob.mobId, mob.elite, mob.lastPos);
        String playerName = getLocalPlayerName();
        DropStats.RawEvent event = stats.recordKill(playerName, mob.floorNumber, mob.floorName, mob.mobName, mob.mobId, mob.elite);
        activeKillWindows.add(new KillWindow(mob.floorNumber, mob.floorName, mob.mobName, mob.mobId, mob.elite, mob.lastPos, now));
        CommunitySync.schedulePush(stats);
        summaryDirty = false;
        debugChat("Kill recorded [" + mob.floorName + (mob.elite ? " | ELITE" : "") + "]: " + mob.mobName);
    }

    private void recordDropEvent(int floorNumber, String floorName, String mobName, String mobId, boolean elite,
                                 DropStats.ItemInfo info, int quantity, String source) {
        String playerName = getLocalPlayerName();
        DropStats.RawEvent event = stats.recordDrop(playerName, floorNumber, floorName, mobName, mobId, elite, info, quantity, source);
        CommunitySync.schedulePush(stats);
        summaryDirty = false;
        debugChat("Drop recorded [" + floorName + (elite ? " | ELITE" : "") + " | " + source + "]: " + mobName + " -> " + info.displayName() + " x" + quantity);
    }

    private static boolean resolveMobElite(ClientLevel level, LivingEntity living, String mobName) {
        if (mobName != null && !mobName.isBlank()) {
            if (ELITE_NAME_PATTERN.matcher(mobName).find()
                    || ELITE_VARIANT_FALLBACK_PATTERN.matcher(mobName.trim()).find()) {
                return true;
            }
        }
        if (living != null) {
            if (living.hasCustomName() && living.getCustomName() != null) {
                String custom = stripFormatting(EnglishTextResolver.toEnglishString(living.getCustomName()));
                if (ELITE_NAME_PATTERN.matcher(custom).find()
                        || ELITE_VARIANT_FALLBACK_PATTERN.matcher(custom.trim()).find()) {
                    return true;
                }
            }
            for (Entity passenger : living.getPassengers()) {
                String raw = readEntityLabelText(passenger);
                if (raw != null && !raw.isBlank()) {
                    String clean = stripFormatting(raw);
                    if (ELITE_NAME_PATTERN.matcher(clean).find()
                            || ELITE_VARIANT_FALLBACK_PATTERN.matcher(clean.trim()).find()) {
                        return true;
                    }
                }
            }
            if (level != null) {
                AABB above = living.getBoundingBox().inflate(1.2, 2.8, 1.2);
                for (Entity candidate : level.getEntities(living, above)) {
                    if (!isHologramOwnedByMob(level, living, candidate)) {
                        continue;
                    }
                    String raw = readEntityLabelText(candidate);
                    if (raw != null && !raw.isBlank()) {
                        String clean = stripFormatting(raw);
                        if (ELITE_NAME_PATTERN.matcher(clean).find()
                                || ELITE_VARIANT_FALLBACK_PATTERN.matcher(clean.trim()).find()) {
                            return true;
                        }
                    }
                }
            }
        }
        return false;
    }

    private static String getLocalPlayerName() {
        return "";
    }

    public String getCurrentFloorName() {
        ClientLevel level = Minecraft.getInstance().level;
        return level == null ? "" : resolveFloor(level).floorName();
    }

    private static FloorInfo resolveFloor(ClientLevel level) {
        if (level == null) {
            return new FloorInfo(9999, "Unknown Floor");
        }
        String path = level.dimension().identifier().getPath();
        Matcher m = FLOOR_PATTERN.matcher(path);
        if (m.find()) {
            try {
                int num = Integer.parseInt(m.group(1));
                return new FloorInfo(num, "Floor " + num);
            } catch (NumberFormatException ignored) {
            }
        }
        return new FloorInfo(9999, formatEntityIdFallback(path));
    }

    private KillWindow findClosestKillWindow(Vec3 pos, double maxRadiusSq, long now) {
        long windowMs = ClientConfig.DROP_ATTRIBUTION_WINDOW_MS.get();
        KillWindow best = null;
        double bestDistSq = maxRadiusSq;
        for (KillWindow kw : activeKillWindows) {
            if (now - kw.killedAtMs > windowMs) {
                continue;
            }
            double distSq = kw.deathPos.distanceToSqr(pos);
            if (distSq <= bestDistSq) {
                bestDistSq = distSq;
                best = kw;
            }
        }
        return best;
    }

    private KillWindow findBestInventoryKillWindow(long detectedAtMs) {
        long windowMs = ClientConfig.INVENTORY_DROP_ATTRIBUTION_WINDOW_MS.get();
        KillWindow bestPast = null;
        long bestPastDelta = Long.MAX_VALUE;
        KillWindow bestFuture = null;
        long bestFutureDelta = Long.MAX_VALUE;
        for (int i = activeKillWindows.size() - 1; i >= 0; i--) {
            KillWindow kw = activeKillWindows.get(i);
            if (!kw.canAcceptInventoryDrop(detectedAtMs, windowMs)) {
                continue;
            }
            if (kw.killedAtMs <= detectedAtMs) {
                long delta = detectedAtMs - kw.killedAtMs;
                if (bestPast == null || delta < bestPastDelta) {
                    bestPast = kw;
                    bestPastDelta = delta;
                }
            } else {
                long delta = kw.killedAtMs - detectedAtMs;
                if (bestFuture == null || delta < bestFutureDelta) {
                    bestFuture = kw;
                    bestFutureDelta = delta;
                }
            }
        }
        return bestPast != null ? bestPast : bestFuture;
    }

    private KillWindow promotePendingDespawnNear(Vec3 pos, double maxRadiusSq, long now) {
        Iterator<PendingDespawnKill> it = pendingDespawnKills.iterator();
        while (it.hasNext()) {
            PendingDespawnKill pending = it.next();
            if (now - pending.leftAtMs <= 3000L && pending.mob.lastPos.distanceToSqr(pos) <= maxRadiusSq) {
                it.remove();
                recordMobKill(pending.mob, pending.leftAtMs);
                return activeKillWindows.get(activeKillWindows.size() - 1);
            }
        }
        return null;
    }

    private KillWindow promoteMostRecentPendingDespawn(long detectedAtMs) {
        int bestIdx = -1;
        PendingDespawnKill best = null;
        long bestDelta = Long.MAX_VALUE;
        for (int i = pendingDespawnKills.size() - 1; i >= 0; i--) {
            PendingDespawnKill pending = pendingDespawnKills.get(i);
            if (detectedAtMs < pending.leftAtMs - PRE_KILL_INVENTORY_BUFFER_MS
                    || detectedAtMs - pending.leftAtMs > 3000L) {
                continue;
            }
            long delta = Math.abs(detectedAtMs - pending.leftAtMs);
            boolean better = best == null
                    || (pending.damagedOrEngaged && !best.damagedOrEngaged)
                    || (pending.damagedOrEngaged == best.damagedOrEngaged && delta < bestDelta);
            if (better) {
                best = pending;
                bestIdx = i;
                bestDelta = delta;
            }
        }
        if (best != null) {
            pendingDespawnKills.remove(bestIdx);
            recordMobKill(best.mob, best.leftAtMs);
            return activeKillWindows.get(activeKillWindows.size() - 1);
        }
        return null;
    }

    private RecentDeathSound consumeMatchingDeathSound(Vec3 pos, String mobId, String mobName, long now) {
        double maxDistSq = 30.25; // 5.5 blocks
        RecentDeathSound best = null;
        double bestDistSq = maxDistSq;
        for (RecentDeathSound sound : recentDeathSounds) {
            if (sound.consumed || now - sound.playedAtMs > 1500L) {
                continue;
            }
            if (sound.entityHint != null && !doesSoundHintMatchMob(sound.entityHint, mobId, mobName)) {
                continue;
            }
            double distSq = sound.pos.distanceToSqr(pos);
            if (distSq <= bestDistSq) {
                bestDistSq = distSq;
                best = sound;
            }
        }
        if (best != null) {
            best.consumed = true;
        }
        return best;
    }

    private void recordUncreditedNearbyDeath(int entityId, String mobName, String mobId, boolean elite, long now) {
        if (mobName == null || mobName.isBlank()) {
            return;
        }
        recentUncreditedDeaths.putIfAbsent(entityId, new UncreditedDeath(entityId, mobName, mobId, elite, now));
    }

    private void pruneExpiredState(long now) {
        long killWindowExpireMs = Math.max(
                Math.max(ClientConfig.DROP_ATTRIBUTION_WINDOW_MS.get(), ClientConfig.INVENTORY_DROP_ATTRIBUTION_WINDOW_MS.get()),
                5000L);
        activeKillWindows.removeIf(kw -> now - kw.killedAtMs > killWindowExpireMs);
        pendingDespawnKills.removeIf(p -> now - p.leftAtMs > killWindowExpireMs);
        recentDeathSounds.removeIf(s -> s.consumed || now - s.playedAtMs > 1500L);
        recentUncreditedDeaths.entrySet().removeIf(e -> now - e.getValue().diedAtMs > killWindowExpireMs);
        recentWorldPickups.removeIf(p -> now - p.pickedUpAtMs > 1000L);
        recentUseRemainders.entrySet().removeIf(e -> now - e.getValue() > CONSUMABLE_REMAINDER_SUPPRESS_MS);
        nearbyMobSnapshots.entrySet().removeIf(e -> now - e.getValue().lastSeenAtMs > 5000L);
    }

    private boolean isLikelyPlayerSelfDrop(ItemEntity itemEntity, LocalPlayer player, long now) {
        if (now - lastSelfDropMs <= 600L && itemEntity.distanceToSqr(player.getEyePosition()) <= 4.0) {
            return true;
        }
        return itemEntity.getOwner() instanceof Player
                || (itemEntity.getOwner() != null && itemEntity.getOwner().getUUID().equals(player.getUUID()));
    }

    private static boolean isSurvivalMode(Minecraft mc) {
        return mc != null && mc.gameMode != null && mc.gameMode.getPlayerMode() == GameType.SURVIVAL;
    }

    private boolean isTrackableMob(LivingEntity living) {
        return isTrackableEntityType(living);
    }

    private List<ItemStack> collectTrackedPlayerStacks(LocalPlayer player) {
        List<ItemStack> stacks = new ArrayList<>();
        Inventory inv = player.getInventory();
        int maxInvSlots = inv.getContainerSize(); // includes vanilla (main/armor/offhand/etc.) and SAO extra slots
        for (int i = 0; i < maxInvSlots; i++) {
            addStackAndContained(stacks, inv.getItem(i), 0);
        }

        if (player.containerMenu != null) {
            addStackAndContained(stacks, player.containerMenu.getCarried(), 0);
        }

        // Also scan synced Player ItemStack/List<ItemStack> attachments (e.g., SAO overflow/gear bags)
        for (AttachmentType<?> type : NeoForgeRegistries.ATTACHMENT_TYPES) {
            try {
                if (!player.hasData(type)) {
                    continue;
                }
                Object value = player.getExistingDataOrNull(type);
                if (value instanceof ItemStack s) {
                    addStackAndContained(stacks, s, 0);
                } else if (value instanceof Collection<?> col) {
                    for (Object el : col) {
                        if (el instanceof ItemStack s) {
                            addStackAndContained(stacks, s, 0);
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        return stacks;
    }

    private static void addStackAndContained(List<ItemStack> out, ItemStack stack, int depth) {
        if (stack == null || stack.isEmpty()) {
            return;
        }
        out.add(stack);
        if (depth >= 2) {
            return;
        }
        ItemContainerContents container = stack.get(DataComponents.CONTAINER);
        if (container != null) {
            for (ItemStackTemplate tmpl : container.nonEmptyItems()) {
                addStackAndContained(out, tmpl.create(), depth + 1);
            }
        }
        BundleContents bundle = stack.get(DataComponents.BUNDLE_CONTENTS);
        if (bundle != null) {
            for (ItemStackTemplate tmpl : bundle.items()) {
                addStackAndContained(out, tmpl.create(), depth + 1);
            }
        }
    }

    private static Map<ItemSignature, Integer> countBySignature(List<ItemStack> stacks) {
        Map<ItemSignature, Integer> counts = new HashMap<>();
        for (ItemStack stack : stacks) {
            counts.merge(ItemSignature.of(stack), stack.getCount(), Integer::sum);
        }
        return counts;
    }

    private static Map<NameKey, Integer> countByName(List<ItemStack> stacks) {
        Map<NameKey, Integer> counts = new HashMap<>();
        for (ItemStack stack : stacks) {
            counts.merge(NameKey.of(stack), stack.getCount(), Integer::sum);
        }
        return counts;
    }

    private static Map<ItemSignature, ItemStack> sampleBySignature(List<ItemStack> stacks) {
        Map<ItemSignature, ItemStack> samples = new HashMap<>();
        for (ItemStack stack : stacks) {
            samples.putIfAbsent(ItemSignature.of(stack), stack.copy());
        }
        return samples;
    }

    private static DropStats.ItemInfo extractItemInfo(ItemStack stack) {
        String itemId = BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
        String displayName = stripFormatting(EnglishTextResolver.getEnglishHoverName(stack));
        if (displayName.isBlank()) {
            displayName = itemId;
        }
        String rarity = stack.getRarity().name();
        String stackOrDurability = stack.isDamageableItem()
                ? ("Durability: " + stack.getMaxDamage())
                : ("Max Stack: " + stack.getMaxStackSize());

        StringBuilder tooltipStats = new StringBuilder();
        try {
            Minecraft mc = Minecraft.getInstance();
            if (mc.level != null && mc.player != null) {
                ItemStack cleanStack = stack;
                if (stack.has(DataComponents.DAMAGE)) {
                    cleanStack = stack.copy();
                    cleanStack.remove(DataComponents.DAMAGE);
                }
                final ItemStack tooltipStack = cleanStack;
                List<Component> lines = EnglishTextResolver.withEnglishLanguage(() -> tooltipStack.getTooltipLines(
                        Item.TooltipContext.of(mc.level, mc.player),
                        mc.player,
                        ClientTooltipFlag.of(TooltipFlag.Default.NORMAL)
                ));
                // Skip line 0 (display name already recorded in its own column)
                for (int i = 1; i < lines.size(); i++) {
                    String line = stripFormatting(EnglishTextResolver.toEnglishString(lines.get(i)));
                    if (!line.isBlank()) {
                        if (!tooltipStats.isEmpty()) {
                            tooltipStats.append('\n');
                        }
                        tooltipStats.append(line);
                    }
                }
            }
        } catch (Throwable ignored) {
        }

        return new DropStats.ItemInfo(itemId, displayName, rarity, stackOrDurability, tooltipStats.toString());
    }

    private void snapshotInventoryBaseline() {
        Minecraft mc = Minecraft.getInstance();
        LocalPlayer player = mc.player;
        if (player != null) {
            List<ItemStack> trackedStacks = collectTrackedPlayerStacks(player);
            lastInventoryCounts = countBySignature(trackedStacks);
            lastInventoryCountsByName = countByName(trackedStacks);
            inventoryInitialized = true;
            lastObservedMenu = player.containerMenu;
        }
    }

    private static boolean isEntityDeadOrDying(LivingEntity living) {
        return living.isDeadOrDying() || living.getHealth() <= 0.0f || living.deathTime > 0 || !living.isAlive();
    }

    private boolean hasDyingUnengagedMobNear(ClientLevel level, Vec3 pos, double maxDistSq) {
        if (level == null) {
            return false;
        }
        double radius = Math.sqrt(maxDistSq) + 1.0;
        AABB box = new AABB(pos.x - radius, pos.y - radius, pos.z - radius,
                pos.x + radius, pos.y + radius, pos.z + radius);
        for (LivingEntity living : level.getEntitiesOfClass(LivingEntity.class, box, this::isTrackableMob)) {
            if (living.position().distanceToSqr(pos) > maxDistSq) {
                continue;
            }
            if (isEntityDeadOrDying(living)) {
                EngagedMob engaged = engagedMobs.get(living.getId());
                if (engaged == null || engaged.killRecorded) {
                    return true;
                }
            }
        }
        return false;
    }

    private static String extractDeathSoundEntityHint(String soundId) {
        if (soundId == null) {
            return null;
        }
        int colon = soundId.indexOf(':');
        String path = colon >= 0 ? soundId.substring(colon + 1) : soundId;
        if (!path.endsWith(".death")) {
            return null;
        }
        String prefix = path.substring(0, path.length() - ".death".length());
        int lastDot = prefix.lastIndexOf('.');
        String token = lastDot >= 0 ? prefix.substring(lastDot + 1) : prefix;
        token = token.trim().toLowerCase(Locale.ROOT);
        if (token.isEmpty() || "generic".equals(token) || "mob".equals(token) || "entity".equals(token)) {
            return null;
        }
        return token;
    }

    private static boolean doesSoundHintMatchMob(String hint, String mobId, String mobName) {
        if (hint == null || hint.isEmpty()) {
            return true;
        }
        String normHint = hint.replace('_', ' ');
        if (mobId != null && mobId.toLowerCase(Locale.ROOT).contains(hint)) {
            return true;
        }
        if (mobName != null && mobName.toLowerCase(Locale.ROOT).contains(normHint)) {
            return true;
        }
        return false;
    }

    private String normalizeMobName(String rawName, String mobId, boolean elite, boolean fromLabel) {
        if (rawName == null || rawName.isBlank()) {
            return "";
        }
        String trimmed = rawName.trim();
        if (elite) {
            if (trimmed.regionMatches(true, 0, "Elite ", 0, 6)) {
                String afterElite = trimmed.substring(6).trim();
                String strippedAfter = stripKnownVariantPrefix(afterElite, mobId);
                if (!strippedAfter.equals(afterElite)) {
                    return trimmed.substring(0, 6) + strippedAfter;
                }
            }
            return trimmed;
        }

        String normalized = trimmed;
        String safeMobId = mobId == null ? "" : mobId.trim().toLowerCase(Locale.ROOT);
        String knownBase = (!safeMobId.isEmpty() && fromLabel) ? baseNameByMobId.get(safeMobId) : null;
        if (knownBase != null && isSingleWordPrefixedVariant(normalized, knownBase)) {
            normalized = knownBase;
        } else {
            normalized = stripKnownVariantPrefix(normalized, safeMobId);
        }

        if (fromLabel && !safeMobId.isEmpty() && !"Unknown Mob".equals(normalized)) {
            if (knownBase == null || isSingleWordPrefixedVariant(knownBase, normalized)) {
                baseNameByMobId.put(safeMobId, normalized);
            }
        }
        return normalized;
    }

    private static String stripKnownVariantPrefix(String name, String mobId) {
        if (name == null || name.isBlank()) {
            return "";
        }
        int spaceIdx = name.indexOf(' ');
        if (spaceIdx <= 0) {
            return name;
        }
        String firstToken = name.substring(0, spaceIdx);
        String remainder = name.substring(spaceIdx + 1).trim();
        if (remainder.isBlank()) {
            return name;
        }
        String lowerToken = firstToken.toLowerCase(Locale.ROOT);
        if (!KNOWN_VARIANT_PREFIXES.contains(lowerToken)) {
            return name;
        }
        if (isMobIdToken(mobId, lowerToken)) {
            return name;
        }
        // Guard base names like "Cinder Raptor" where "Cinder" is part of a 2-word base name
        if ("cinder".equals(lowerToken) && remainder.indexOf(' ') < 0) {
            return name;
        }
        return remainder;
    }

    private static boolean isMobIdToken(String mobId, String lowerToken) {
        if (mobId == null || mobId.isBlank() || lowerToken == null || lowerToken.isBlank()) {
            return false;
        }
        int colon = mobId.indexOf(':');
        String path = (colon >= 0 ? mobId.substring(colon + 1) : mobId).toLowerCase(Locale.ROOT);
        String[] parts = path.split("[_\\-]+");
        for (String part : parts) {
            if (part.equals(lowerToken)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isSingleWordPrefixedVariant(String candidate, String baseName) {
        if (candidate == null || baseName == null || candidate.length() <= baseName.length() + 1) {
            return false;
        }
        int splitIdx = candidate.length() - baseName.length() - 1;
        if (candidate.charAt(splitIdx) != ' ') {
            return false;
        }
        if (!candidate.regionMatches(true, splitIdx + 1, baseName, 0, baseName.length())) {
            return false;
        }
        String prefix = candidate.substring(0, splitIdx).trim();
        return !prefix.isEmpty() && prefix.indexOf(' ') < 0;
    }

    private static boolean sharesTrailingBasePhrase(String nameA, String nameB, boolean allowSingleWordBase) {
        if (isSingleWordPrefixedVariant(nameA, nameB) || isSingleWordPrefixedVariant(nameB, nameA)) {
            String shorter = nameA.length() <= nameB.length() ? nameA : nameB;
            return allowSingleWordBase || shorter.indexOf(' ') >= 0;
        }
        int spaceA = nameA.indexOf(' ');
        int spaceB = nameB.indexOf(' ');
        if (spaceA <= 0 || spaceB <= 0) {
            return false;
        }
        String tailA = nameA.substring(spaceA + 1).trim();
        String tailB = nameB.substring(spaceB + 1).trim();
        if (tailA.isEmpty() || !tailA.equalsIgnoreCase(tailB)) {
            return false;
        }
        return allowSingleWordBase || tailA.indexOf(' ') >= 0;
    }

    private static boolean isSameMobType(String mobNameA, String mobIdA, boolean eliteA,
                                         String mobNameB, String mobIdB, boolean eliteB) {
        if (eliteA != eliteB) {
            return false;
        }
        String nameA = mobNameA == null ? "" : mobNameA.trim();
        String nameB = mobNameB == null ? "" : mobNameB.trim();
        String idA = mobIdA == null ? "" : mobIdA.trim();
        String idB = mobIdB == null ? "" : mobIdB.trim();
        return nameA.equalsIgnoreCase(nameB) && idA.equalsIgnoreCase(idB);
    }

    private List<String> collectAmbiguousInventoryCandidates(KillWindow matched, long detectedAtMs, long now) {
        Set<String> candidates = new LinkedHashSet<>();
        List<KillWindow> conflictingWindows = new ArrayList<>();
        boolean hasOtherSpecies = matched.ambiguousOverlap;
        candidates.add(matched.mobName);
        long inventoryWindowMs = ClientConfig.INVENTORY_DROP_ATTRIBUTION_WINDOW_MS.get();
        boolean matchedIsFutureKill = matched.killedAtMs > detectedAtMs;

        for (KillWindow kw : activeKillWindows) {
            if (kw == matched) {
                continue;
            }
            if (isSameMobType(kw.mobName, kw.mobId, kw.elite, matched.mobName, matched.mobId, matched.elite)) {
                continue;
            }
            boolean eligibleOverlap = kw.canAcceptInventoryDrop(detectedAtMs, inventoryWindowMs);
            boolean earlierKillBeforeFutureMatch = matchedIsFutureKill
                    && kw.killedAtMs <= detectedAtMs
                    && kw.isWithinRawInventoryWindow(detectedAtMs, inventoryWindowMs);
            if (eligibleOverlap || earlierKillBeforeFutureMatch) {
                hasOtherSpecies = true;
                candidates.add(kw.mobName);
                conflictingWindows.add(kw);
            }
        }
        for (PendingDespawnKill pending : pendingDespawnKills) {
            if (detectedAtMs >= pending.leftAtMs - PRE_KILL_INVENTORY_BUFFER_MS
                    && detectedAtMs - pending.leftAtMs <= inventoryWindowMs
                    && !isSameMobType(pending.mob.mobName, pending.mob.mobId, pending.mob.elite,
                            matched.mobName, matched.mobId, matched.elite)) {
                hasOtherSpecies = true;
                candidates.add(pending.mob.mobName);
            }
        }
        for (UncreditedDeath ud : recentUncreditedDeaths.values()) {
            if (detectedAtMs >= ud.diedAtMs - PRE_KILL_INVENTORY_BUFFER_MS
                    && detectedAtMs - ud.diedAtMs <= inventoryWindowMs
                    && !isSameMobType(ud.mobName, ud.mobId, ud.elite,
                            matched.mobName, matched.mobId, matched.elite)) {
                hasOtherSpecies = true;
                candidates.add(ud.mobName);
            }
        }
        if (hasOtherSpecies) {
            matched.ambiguousOverlap = true;
            for (KillWindow conflict : conflictingWindows) {
                conflict.ambiguousOverlap = true;
            }
            return List.copyOf(candidates);
        }
        return List.of();
    }

    private List<String> collectAmbiguousWorldCandidates(Vec3 itemPos, KillWindow matched, double maxRadiusSq) {
        Set<String> candidates = new LinkedHashSet<>();
        boolean hasOtherSpecies = false;
        candidates.add(matched.mobName);
        double matchedDist = Math.sqrt(matched.deathPos.distanceToSqr(itemPos));
        for (KillWindow kw : activeKillWindows) {
            if (kw == matched) {
                continue;
            }
            if (Math.abs(kw.killedAtMs - matched.killedAtMs) > MULTI_MOB_AMBIGUITY_WINDOW_MS) {
                continue;
            }
            if (isSameMobType(kw.mobName, kw.mobId, kw.elite, matched.mobName, matched.mobId, matched.elite)) {
                continue;
            }
            double otherDistSq = kw.deathPos.distanceToSqr(itemPos);
            if (otherDistSq <= maxRadiusSq) {
                double otherDist = Math.sqrt(otherDistSq);
                if (otherDist - matchedDist <= MULTI_MOB_WORLD_TIE_MARGIN) {
                    hasOtherSpecies = true;
                    candidates.add(kw.mobName);
                }
            }
        }
        return hasOtherSpecies ? List.copyOf(candidates) : List.of();
    }

    private static String resolveMobName(ClientLevel level, LivingEntity living) {
        return resolveMobNameInfo(level, living).name();
    }

    private static ResolvedName resolveMobNameInfo(ClientLevel level, LivingEntity living) {
        if (living.hasCustomName() && living.getCustomName() != null) {
            String custom = cleanMobLabel(EnglishTextResolver.toEnglishString(living.getCustomName()));
            if (!custom.isBlank()) {
                return new ResolvedName(custom, true);
            }
        }

        for (Entity passenger : living.getPassengers()) {
            String parsed = extractHologramLabel(passenger);
            if (!parsed.isBlank()) {
                return new ResolvedName(parsed, true);
            }
        }

        AABB above = living.getBoundingBox().inflate(1.2, 2.8, 1.2);
        List<Entity> nearby = level.getEntities(living, above);
        nearby.sort(Comparator.comparingDouble(e -> hologramAlignmentScore(living, e)));

        for (Entity candidate : nearby) {
            if (!isHologramOwnedByMob(level, living, candidate)) {
                continue;
            }
            String parsed = extractHologramLabel(candidate);
            if (!parsed.isBlank()) {
                return new ResolvedName(parsed, true);
            }
        }

        String fallback = stripFormatting(EnglishTextResolver.toEnglishString(living.getType().getDescription()));
        if (fallback.isBlank() || fallback.startsWith("entity.")) {
            return new ResolvedName(formatEntityIdFallback(BuiltInRegistries.ENTITY_TYPE.getKey(living.getType()).getPath()), false);
        }
        return new ResolvedName(fallback, false);
    }

    private static boolean isHologramOwnedByMob(ClientLevel level, LivingEntity living, Entity candidate) {
        if (candidate == null || living == null) {
            return false;
        }
        if (!(candidate instanceof Display.TextDisplay)
                && !(candidate instanceof ArmorStand stand && stand.hasCustomName() && stand.getCustomName() != null)) {
            return false;
        }
        Entity vehicle = candidate.getVehicle();
        if (vehicle != null) {
            return vehicle == living;
        }
        double dx = candidate.getX() - living.getX();
        double dz = candidate.getZ() - living.getZ();
        double maxHoriz = Math.max(0.75, living.getBbWidth() * 0.65);
        if (dx * dx + dz * dz > maxHoriz * maxHoriz) {
            return false;
        }
        if (candidate.getY() < living.getY() + living.getBbHeight() * 0.3
                || candidate.getY() > living.getY() + living.getBbHeight() + 2.2) {
            return false;
        }
        if (level != null) {
            double selfScore = hologramAlignmentScore(living, candidate);
            AABB checkBox = candidate.getBoundingBox().inflate(1.5, 2.5, 1.5);
            for (LivingEntity other : level.getEntitiesOfClass(LivingEntity.class, checkBox, DropTrackerEngine::isTrackableEntityType)) {
                if (other == living || !other.isAlive()) {
                    continue;
                }
                if (hologramAlignmentScore(other, candidate) + 0.05 < selfScore) {
                    return false;
                }
            }
        }
        return true;
    }

    private static double hologramAlignmentScore(LivingEntity living, Entity candidate) {
        double dx = candidate.getX() - living.getX();
        double dz = candidate.getZ() - living.getZ();
        double horizSq = dx * dx + dz * dz;
        double targetY = living.getY() + living.getBbHeight() + 0.35;
        double dy = candidate.getY() - targetY;
        double belowMidPenalty = candidate.getY() < (living.getY() + living.getBbHeight() * 0.45) ? 9.0 : 0.0;
        return horizSq * 6.0 + dy * dy + belowMidPenalty;
    }

    private static String extractHologramLabel(Entity candidate) {
        String raw = readEntityLabelText(candidate);
        if (raw != null && !raw.isBlank()) {
            return pickBestHologramLine(raw);
        }
        return "";
    }

    private static String readEntityLabelText(Entity candidate) {
        if (candidate instanceof Display.TextDisplay textDisplay) {
            Display.TextDisplay.TextRenderState state = textDisplay.textRenderState();
            if (state != null && state.text() != null) {
                return EnglishTextResolver.toEnglishString(state.text());
            }
        } else if (candidate instanceof ArmorStand stand && stand.hasCustomName() && stand.getCustomName() != null) {
            return EnglishTextResolver.toEnglishString(stand.getCustomName());
        }
        return null;
    }

    private static String formatEntityIdFallback(String path) {
        if (path == null || path.isBlank()) {
            return "Unknown Mob";
        }
        String[] parts = path.split("_");
        StringBuilder sb = new StringBuilder();
        for (String part : parts) {
            if (part.isEmpty()) {
                continue;
            }
            if (!sb.isEmpty()) {
                sb.append(' ');
            }
            sb.append(Character.toUpperCase(part.charAt(0)));
            if (part.length() > 1) {
                sb.append(part.substring(1));
            }
        }
        return sb.toString();
    }

    private static String pickBestHologramLine(String rawText) {
        String[] lines = rawText.split("\\r?\\n");
        for (String line : lines) {
            String clean = cleanMobLabel(line);
            if (!clean.isBlank() && !PURE_HEALTH_LINE.matcher(clean).matches()) {
                return clean;
            }
        }
        return "";
    }

    private static String cleanMobLabel(String text) {
        String stripped = stripFormatting(text);
        stripped = HEALTH_SUFFIX.matcher(stripped).replaceAll("").trim();
        return stripped;
    }

    private static String stripFormatting(String text) {
        String result = ChatFormatting.stripFormatting(text);
        return result == null ? "" : result.trim();
    }

    private static void debugChat(String message) {
        if (!ClientConfig.DEBUG_LOGGING.get()) {
            return;
        }
        LocalPlayer player = Minecraft.getInstance().player;
        if (player != null) {
            player.sendSystemMessage(Component.literal("[MDT Debug] " + message).withStyle(ChatFormatting.GRAY));
        }
    }
}
