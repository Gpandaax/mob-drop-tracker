package com.mobdroptracker;

import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.brigadier.Command;
import com.mojang.brigadier.arguments.StringArgumentType;
import net.minecraft.ChatFormatting;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.ResourceManagerReloadListener;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.config.ModConfig;
import net.neoforged.neoforge.client.event.AddClientReloadListenersEvent;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.InputEvent;
import net.neoforged.neoforge.client.event.RegisterClientCommandsEvent;
import net.neoforged.neoforge.client.event.RegisterGuiLayersEvent;
import net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent;
import net.neoforged.neoforge.client.event.ScreenEvent;
import net.neoforged.neoforge.client.event.sound.PlaySoundEvent;
import net.neoforged.neoforge.client.gui.ConfigurationScreen;
import net.neoforged.neoforge.client.gui.IConfigScreenFactory;
import net.neoforged.neoforge.client.gui.VanillaGuiLayers;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.entity.EntityJoinLevelEvent;
import net.neoforged.neoforge.event.entity.EntityLeaveLevelEvent;
import net.neoforged.neoforge.event.entity.player.AttackEntityEvent;
import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent;
import org.lwjgl.glfw.GLFW;

/**
 * Client-only NeoForge mod entry point for Mob Drop Tracker.
 */
@Mod(value = MobDropTrackerMod.MODID, dist = Dist.CLIENT)
public class MobDropTrackerMod {
    public static final String MODID = "mobdroptracker";

    private static final KeyMapping.Category KEY_CATEGORY = new KeyMapping.Category(
            Identifier.fromNamespaceAndPath(MODID, "general")
    );

    private static final KeyMapping TOGGLE_TRACKING_KEY = new KeyMapping(
            "key.mobdroptracker.toggle_tracking",
            InputConstants.Type.KEYSYM,
            GLFW.GLFW_KEY_K,
            KEY_CATEGORY
    );

    private static final KeyMapping TOGGLE_HUD_KEY = new KeyMapping(
            "key.mobdroptracker.toggle_hud",
            InputConstants.Type.KEYSYM,
            InputConstants.UNKNOWN.getValue(),
            KEY_CATEGORY
    );

    private final DropTrackerEngine engine = new DropTrackerEngine();

    public MobDropTrackerMod(IEventBus modEventBus, ModContainer container) {
        container.registerConfig(ModConfig.Type.CLIENT, ClientConfig.SPEC);
        container.registerExtensionPoint(IConfigScreenFactory.class, ConfigurationScreen::new);

        modEventBus.addListener(this::onRegisterKeyMappings);
        modEventBus.addListener(this::onRegisterGuiLayers);
        modEventBus.addListener(this::onAddClientReloadListeners);

        NeoForge.EVENT_BUS.addListener(this::onClientTick);
        NeoForge.EVENT_BUS.addListener(EventPriority.LOWEST, true, this::onAttackEntity);
        NeoForge.EVENT_BUS.addListener(EventPriority.LOWEST, true, this::onInteractionKey);
        NeoForge.EVENT_BUS.addListener(EventPriority.LOWEST, true, this::onRightClickBlock);
        NeoForge.EVENT_BUS.addListener(EventPriority.LOWEST, true, this::onLeftClickBlock);
        NeoForge.EVENT_BUS.addListener(EventPriority.LOWEST, this::onKeyInput);
        NeoForge.EVENT_BUS.addListener(EventPriority.LOWEST, this::onMouseInput);
        NeoForge.EVENT_BUS.addListener(EventPriority.LOWEST, true, this::onScreenOpening);
        NeoForge.EVENT_BUS.addListener(EventPriority.LOWEST, this::onScreenClosing);
        NeoForge.EVENT_BUS.addListener(EventPriority.LOWEST, true, this::onScreenMousePressed);
        NeoForge.EVENT_BUS.addListener(EventPriority.LOWEST, true, this::onScreenMouseReleased);
        NeoForge.EVENT_BUS.addListener(EventPriority.LOWEST, true, this::onScreenMouseScrolled);
        NeoForge.EVENT_BUS.addListener(EventPriority.LOWEST, true, this::onScreenKeyPressed);
        NeoForge.EVENT_BUS.addListener(this::onPlaySound);
        NeoForge.EVENT_BUS.addListener(this::onEntityJoinLevel);
        NeoForge.EVENT_BUS.addListener(this::onEntityLeaveLevel);
        NeoForge.EVENT_BUS.addListener(this::onLoggedIn);
        NeoForge.EVENT_BUS.addListener(this::onLoggedOut);
        NeoForge.EVENT_BUS.addListener(this::onRegisterClientCommands);
    }

    private void onRegisterKeyMappings(RegisterKeyMappingsEvent event) {
        event.registerCategory(KEY_CATEGORY);
        event.register(TOGGLE_TRACKING_KEY);
        event.register(TOGGLE_HUD_KEY);
    }

    private void onRegisterGuiLayers(RegisterGuiLayersEvent event) {
        event.registerAbove(
                VanillaGuiLayers.HOTBAR,
                Identifier.fromNamespaceAndPath(MODID, "status_hud"),
                this::renderStatusHud
        );
    }

    private void onAddClientReloadListeners(AddClientReloadListenersEvent event) {
        event.addListener(
                Identifier.fromNamespaceAndPath(MODID, "english_language"),
                (ResourceManagerReloadListener) EnglishTextResolver::reload
        );
    }

    private void renderStatusHud(GuiGraphicsExtractor graphics, DeltaTracker deltaTracker) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.gui.hud.isHidden() || !engine.isHudEnabled()) {
            return;
        }
        boolean blocked = UpdateChecker.isBlockedByMinVersion();
        if (!blocked && !engine.isTrackingEnabled()) {
            return;
        }
        DropStats stats = engine.getStats();
        String floor = engine.getCurrentFloorName();
        String floorPrefix = floor.isBlank() ? "" : (floor + " | ");
        String statusLine = blocked
                ? "[Drop Tracker: UPDATE REQUIRED -> CurseForge]"
                : ("[Drop Tracker: ON] "
                        + floorPrefix
                        + "Kills: " + stats.getTotalKills()
                        + " | Drops: " + stats.getTotalDropItems());
        int color = blocked ? 0xFFFF5555 : 0xFF55FF55;

        int screenWidth = graphics.guiWidth();
        int statusWidth = mc.font.width(statusLine);
        int statusX = (screenWidth - statusWidth) / 2;
        int statusY = 4;

        String lastDrop = blocked ? "" : stats.getLastDropText();
        boolean showLast = !lastDrop.isBlank();
        String lastLine = showLast ? ("Last: " + stats.getLastMobName() + " -> " + lastDrop) : "";
        int lastWidth = showLast ? mc.font.width(lastLine) : 0;

        int boxWidth = Math.max(statusWidth, lastWidth);
        int boxLeft = (screenWidth - boxWidth) / 2 - 4;
        int boxRight = (screenWidth + boxWidth) / 2 + 4;
        int boxBottom = showLast ? 26 : 15;

        graphics.fill(boxLeft, 2, boxRight, boxBottom, 0x88000000);
        graphics.text(mc.font, statusLine, statusX, statusY, color, true);

        if (showLast) {
            int lastX = (screenWidth - lastWidth) / 2;
            graphics.text(mc.font, lastLine, lastX, 15, 0xFFDDDDDD, true);
        }
    }

    private void onClientTick(ClientTickEvent.Post event) {
        while (TOGGLE_TRACKING_KEY.consumeClick()) {
            engine.toggleTracking();
        }
        while (TOGGLE_HUD_KEY.consumeClick()) {
            engine.toggleHud();
        }
        UpdateChecker.tickClient(Minecraft.getInstance());
        engine.onClientTick();
    }

    private void onAttackEntity(AttackEntityEvent event) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player != null && event.getEntity() == mc.player) {
            engine.onPlayerAttack(event.getTarget());
        }
    }

    private void onInteractionKey(InputEvent.InteractionKeyMappingTriggered event) {
        if (event.isAttack() || event.isUseItem()) {
            engine.onCombatInput(event.isAttack());
        }
    }

    private void onRightClickBlock(PlayerInteractEvent.RightClickBlock event) {
        Minecraft mc = Minecraft.getInstance();
        if (event.getLevel().isClientSide() && mc.player != null && event.getEntity() == mc.player) {
            engine.onBlockInteract(event.getPos());
        }
    }

    private void onLeftClickBlock(PlayerInteractEvent.LeftClickBlock event) {
        Minecraft mc = Minecraft.getInstance();
        if (event.getLevel().isClientSide() && mc.player != null && event.getEntity() == mc.player) {
            engine.onBlockInteract(event.getPos());
        }
    }

    private void onKeyInput(InputEvent.Key event) {
        engine.onKeyInput(event);
    }

    private void onMouseInput(InputEvent.MouseButton.Post event) {
        engine.onMouseInput(event);
    }

    private void onScreenOpening(ScreenEvent.Opening event) {
        engine.onScreenOpening(event.getNewScreen());
    }

    private void onScreenClosing(ScreenEvent.Closing event) {
        engine.onScreenClosing(event.getScreen());
    }

    private void onScreenMousePressed(ScreenEvent.MouseButtonPressed.Pre event) {
        engine.onScreenMousePressed(event.getScreen());
    }

    private void onScreenMouseReleased(ScreenEvent.MouseButtonReleased.Pre event) {
        engine.onScreenUiInteraction(event.getScreen());
    }

    private void onScreenMouseScrolled(ScreenEvent.MouseScrolled.Pre event) {
        engine.onScreenUiInteraction(event.getScreen());
    }

    private void onScreenKeyPressed(ScreenEvent.KeyPressed.Pre event) {
        engine.onScreenUiInteraction(event.getScreen());
    }

    private void onPlaySound(PlaySoundEvent event) {
        engine.onPlaySound(event.getSound());
    }

    private void onEntityJoinLevel(EntityJoinLevelEvent event) {
        if (event.getLevel().isClientSide()) {
            engine.onEntityJoinLevel(event.getEntity());
        }
    }

    private void onEntityLeaveLevel(EntityLeaveLevelEvent event) {
        if (event.getLevel().isClientSide()) {
            engine.onEntityLeaveLevel(event.getEntity());
        }
    }

    private void onLoggedIn(ClientPlayerNetworkEvent.LoggingIn event) {
        UpdateChecker.onLoggedIn();
        engine.onLoggedIn();
    }

    private void onLoggedOut(ClientPlayerNetworkEvent.LoggingOut event) {
        engine.onLoggedOut();
    }

    private void onRegisterClientCommands(RegisterClientCommandsEvent event) {
        event.getDispatcher().register(
                Commands.literal("mdt")
                        .executes(ctx -> {
                            engine.toggleTracking();
                            return Command.SINGLE_SUCCESS;
                        })
                        .then(Commands.literal("toggle").executes(ctx -> {
                            engine.toggleTracking();
                            return Command.SINGLE_SUCCESS;
                        }))
                        .then(Commands.literal("on").executes(ctx -> {
                            engine.setTrackingEnabled(true, true);
                            return Command.SINGLE_SUCCESS;
                        }))
                        .then(Commands.literal("off").executes(ctx -> {
                            engine.setTrackingEnabled(false, true);
                            return Command.SINGLE_SUCCESS;
                        }))
                        .then(Commands.literal("hud").executes(ctx -> {
                            engine.toggleHud();
                            return Command.SINGLE_SUCCESS;
                        }))
                        .then(Commands.literal("export").executes(ctx -> {
                            engine.flushSummariesNow();
                            sendChat("Exported Excel (.xlsx), CSV, and TXT logs to: " + DropExporter.getOutputDirectory(), ChatFormatting.GREEN);
                            return Command.SINGLE_SUCCESS;
                        }))
                        .then(Commands.literal("reset").executes(ctx -> {
                            engine.resetSession();
                            sendChat("Session stats reset (append logs preserved).", ChatFormatting.YELLOW);
                            return Command.SINGLE_SUCCESS;
                        }))
                        .then(Commands.literal("status").executes(ctx -> {
                            DropStats stats = engine.getStats();
                            String versionSuffix = "";
                            if (UpdateChecker.isBlockedByMinVersion()) {
                                versionSuffix = " (UPDATE REQUIRED: v" + UpdateChecker.getMinVersion() + "+)";
                            } else if (UpdateChecker.isUpdateAvailable()) {
                                versionSuffix = " (Update available: v" + UpdateChecker.getLatestVersion() + ")";
                            }
                            sendChat("Version: v" + UpdateChecker.getCurrentModVersion() + versionSuffix
                                            + " | Tracking: " + (engine.isTrackingEnabled() && !UpdateChecker.isBlockedByMinVersion() ? "ON" : "OFF")
                                            + " | Seen Tracking: " + (ClientConfig.TRACK_SEEN_MOBS.get() ? "ON" : "OFF")
                                            + " | Kills: " + stats.getTotalKills()
                                            + " | Drops: " + stats.getTotalDropItems()
                                            + " | Seen: " + stats.getSeenMobCount()
                                            + " | Unsent GSheet: " + stats.getUnsentCount()
                                            + " | Folder: " + DropExporter.getOutputDirectory(),
                                    UpdateChecker.isBlockedByMinVersion() ? ChatFormatting.RED : ChatFormatting.AQUA);
                            return Command.SINGLE_SUCCESS;
                        }))
                        .then(Commands.literal("seen")
                                .executes(ctx -> {
                                    setSeenTracking(!ClientConfig.TRACK_SEEN_MOBS.get());
                                    return Command.SINGLE_SUCCESS;
                                })
                                .then(Commands.literal("on").executes(ctx -> {
                                    setSeenTracking(true);
                                    return Command.SINGLE_SUCCESS;
                                }))
                                .then(Commands.literal("off").executes(ctx -> {
                                    setSeenTracking(false);
                                    return Command.SINGLE_SUCCESS;
                                }))
                        )
                        .then(Commands.literal("debug").executes(ctx -> {
                            boolean next = !ClientConfig.DEBUG_LOGGING.get();
                            ClientConfig.DEBUG_LOGGING.set(next);
                            sendChat("Debug chat logging: " + (next ? "ON" : "OFF"), ChatFormatting.GRAY);
                            return Command.SINGLE_SUCCESS;
                        }))
                        .then(Commands.literal("gsheet")
                                .then(Commands.literal("test").executes(ctx -> {
                                    sendChat("Syncing unsent events to Google Sheets...", ChatFormatting.AQUA);
                                    DropStats statsRef = engine.getStats();
                                    Thread t = new Thread(() -> {
                                        String result = GoogleSheetsSync.pushNowSync(statsRef);
                                        ChatFormatting color = result.startsWith("Synced ") ? ChatFormatting.GREEN : ChatFormatting.RED;
                                        Minecraft.getInstance().execute(() -> sendChat(result, color));
                                    }, "MobDropTracker-GSheetTest");
                                    t.setDaemon(true);
                                    t.start();
                                    return Command.SINGLE_SUCCESS;
                                }))
                                .then(Commands.literal("secret")
                                        .then(Commands.literal("clear").executes(ctx -> {
                                            ClientConfig.GOOGLE_SHEET_SECRET.set("");
                                            ClientConfig.SPEC.save();
                                            sendChat("Cleared Google Sheet secret token.", ChatFormatting.YELLOW);
                                            return Command.SINGLE_SUCCESS;
                                        }))
                                        .then(Commands.argument("token", StringArgumentType.greedyString()).executes(ctx -> {
                                            String token = StringArgumentType.getString(ctx, "token").trim();
                                            ClientConfig.GOOGLE_SHEET_SECRET.set(token);
                                            ClientConfig.SPEC.save();
                                            sendChat("Saved Google Sheet secret token.", ChatFormatting.GREEN);
                                            return Command.SINGLE_SUCCESS;
                                        }))
                                )
                        )
        );
    }

    private static void setSeenTracking(boolean enabled) {
        ClientConfig.TRACK_SEEN_MOBS.set(enabled);
        ClientConfig.SPEC.save();
        sendChat("Seen mob tracking (debug): " + (enabled ? "ON" : "OFF"),
                enabled ? ChatFormatting.GREEN : ChatFormatting.YELLOW);
    }

    private static void sendChat(String text, ChatFormatting color) {
        LocalPlayer player = Minecraft.getInstance().player;
        if (player != null) {
            player.sendSystemMessage(Component.literal("[Mob Drop Tracker] " + text).withStyle(color));
        }
    }
}
