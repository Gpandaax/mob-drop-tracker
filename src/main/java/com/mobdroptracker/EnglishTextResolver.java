package com.mobdroptracker;

import com.mojang.logging.LogUtils;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.language.ClientLanguage;
import net.minecraft.locale.Language;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.ComponentContents;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.world.item.ItemStack;
import org.slf4j.Logger;

import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Resolves Minecraft {@link Component} text and tooltips using {@code en_us} translations
 * without altering the player's selected in-game client language.
 */
public final class EnglishTextResolver {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final Pattern FORMAT_PATTERN = Pattern.compile("%(?:(\\d+)\\$)?([A-Za-z%]|$)");

    private static volatile Language englishLanguage;
    private static volatile ResourceManager loadedResourceManager;

    private EnglishTextResolver() {
    }

    /**
     * Reloads the cached {@code en_us} {@link ClientLanguage} from the active resource packs and mods.
     */
    public static synchronized void reload(ResourceManager resourceManager) {
        if (resourceManager == null) {
            englishLanguage = Language.DEFAULT_INSTANCE;
            loadedResourceManager = null;
            return;
        }
        try {
            englishLanguage = ClientLanguage.loadFrom(resourceManager, List.of("en_us"), false);
            loadedResourceManager = resourceManager;
        } catch (Throwable t) {
            LOGGER.warn("Failed to load en_us ClientLanguage; falling back to default English language", t);
            englishLanguage = Language.DEFAULT_INSTANCE;
            loadedResourceManager = resourceManager;
        }
    }

    /**
     * Returns the cached {@code en_us} {@link Language}, lazily loading from {@link Minecraft}'s resource manager if needed.
     */
    public static Language getLanguage() {
        Minecraft mc = Minecraft.getInstance();
        ResourceManager rm = mc != null ? mc.getResourceManager() : null;
        Language cached = englishLanguage;
        if (rm != null && (cached == null || loadedResourceManager != rm)) {
            reload(rm);
            cached = englishLanguage;
        }
        return cached != null ? cached : Language.DEFAULT_INSTANCE;
    }

    /**
     * Renders a {@link Component} tree into an English string using {@code en_us} translations.
     */
    public static String toEnglishString(Component component) {
        if (component == null) {
            return "";
        }
        Language lang = getLanguage();
        StringBuilder out = new StringBuilder();
        appendEnglish(component, lang, out);
        return out.toString();
    }

    /**
     * Resolves an {@link ItemStack}'s hover name in English, guarding any {@code I18n}-based item name builders.
     */
    public static String getEnglishHoverName(ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return "";
        }
        Component hoverName = withEnglishLanguage(stack::getHoverName);
        return toEnglishString(hoverName);
    }

    /**
     * Temporarily injects {@code en_us} as {@link Language#getInstance()} on the client thread while running {@code action}.
     */
    public static <T> T withEnglishLanguage(Supplier<T> action) {
        Minecraft mc = Minecraft.getInstance();
        Language english = getLanguage();
        Language previous = Language.getInstance();
        boolean swap = mc != null && mc.isSameThread() && previous != english;
        if (swap) {
            Language.inject(english);
        }
        try {
            return action.get();
        } finally {
            if (swap) {
                Language.inject(previous);
            }
        }
    }

    private static void appendEnglish(Component component, Language lang, StringBuilder out) {
        ComponentContents contents = component.getContents();
        if (contents instanceof TranslatableContents translatable) {
            appendTranslatable(translatable, lang, out);
        } else {
            contents.visit(text -> {
                out.append(text);
                return Optional.empty();
            });
        }
        for (Component sibling : component.getSiblings()) {
            appendEnglish(sibling, lang, out);
        }
    }

    private static void appendTranslatable(TranslatableContents tc, Language lang, StringBuilder out) {
        String template = tc.getFallback() != null
                ? lang.getOrDefault(tc.getKey(), tc.getFallback())
                : lang.getOrDefault(tc.getKey());
        Object[] args = tc.getArgs();
        Matcher matcher = FORMAT_PATTERN.matcher(template);
        StringBuilder rendered = new StringBuilder(template.length());
        int nextArg = 0;
        int pos = 0;

        while (matcher.find(pos)) {
            if (matcher.start() > pos) {
                String literal = template.substring(pos, matcher.start());
                if (literal.indexOf('%') >= 0) {
                    out.append(template);
                    return;
                }
                rendered.append(literal);
            }

            String type = matcher.group(2);
            String whole = template.substring(matcher.start(), matcher.end());
            if ("%".equals(type) && "%%".equals(whole)) {
                rendered.append('%');
            } else if ("s".equals(type)) {
                int argIndex;
                String indexGroup = matcher.group(1);
                if (indexGroup != null) {
                    try {
                        argIndex = Integer.parseInt(indexGroup) - 1;
                    } catch (NumberFormatException ignored) {
                        out.append(template);
                        return;
                    }
                } else {
                    argIndex = nextArg++;
                }
                if (argIndex < 0 || argIndex >= args.length) {
                    out.append(template);
                    return;
                }
                Object arg = args[argIndex];
                if (arg instanceof Component compArg) {
                    appendEnglish(compArg, lang, rendered);
                } else if (arg == null) {
                    rendered.append("null");
                } else {
                    rendered.append(arg);
                }
            } else {
                out.append(template);
                return;
            }
            pos = matcher.end();
        }

        if (pos < template.length()) {
            String tail = template.substring(pos);
            if (tail.indexOf('%') >= 0) {
                out.append(template);
                return;
            }
            rendered.append(tail);
        }
        out.append(rendered);
    }
}
