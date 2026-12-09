package com.mobdroptracker;

import net.neoforged.fml.ModContainer;
import net.neoforged.neoforgespi.language.IModInfo;

import java.io.InputStream;
import java.net.URL;
import java.security.CodeSource;
import java.security.MessageDigest;
import java.security.cert.Certificate;
import java.util.Locale;

/**
 * Verifies mod metadata and JAR signature at startup to detect tampered or rebranded builds.
 */
public final class BuildIntegrity {
    private static final String EXPECTED_MOD_ID = "mobdroptracker";
    private static final String EXPECTED_NAME = "Mob Drop Tracker";
    private static final String EXPECTED_LICENSE = "All Rights Reserved";
    private static final String EXPECTED_CERT_SHA256 = "E0B302B6DFFEAA36CE7EB4D1D0C1CA3BAC2F6C1AFAEA0348637DDA2479121366";

    private static volatile boolean verified = true;

    private BuildIntegrity() {
    }

    public static void verify(ModContainer container) {
        if (container == null) {
            verified = false;
            return;
        }
        IModInfo info = container.getModInfo();
        if (info == null
                || !EXPECTED_MOD_ID.equals(info.getModId())
                || !EXPECTED_NAME.equals(info.getDisplayName())
                || info.getOwningFile() == null
                || !EXPECTED_LICENSE.equals(info.getOwningFile().getLicense())) {
            verified = false;
            return;
        }
        if (info.getModURL().isPresent()) {
            String url = info.getModURL().get().toString().toLowerCase(Locale.ROOT);
            if (!url.contains("curseforge.com/minecraft/mc-addons/mob-drop-tracker")) {
                verified = false;
                return;
            }
        }

        try {
            CodeSource cs = BuildIntegrity.class.getProtectionDomain().getCodeSource();
            URL loc = cs != null ? cs.getLocation() : null;
            if (loc != null && loc.getPath() != null && loc.getPath().toLowerCase(Locale.ROOT).endsWith(".jar")) {
                ClassLoader cl = BuildIntegrity.class.getClassLoader();
                try (InputStream rsa = cl.getResourceAsStream("META-INF/MDTSIGN.RSA");
                     InputStream sf = cl.getResourceAsStream("META-INF/MDTSIGN.SF")) {
                    if (rsa == null || sf == null) {
                        verified = false;
                        return;
                    }
                }
                Certificate[] certs = cs.getCertificates();
                if (certs != null && certs.length > 0) {
                    MessageDigest md = MessageDigest.getInstance("SHA-256");
                    byte[] digest = md.digest(certs[0].getEncoded());
                    StringBuilder hex = new StringBuilder(digest.length * 2);
                    for (byte b : digest) {
                        hex.append(String.format("%02X", b));
                    }
                    if (!EXPECTED_CERT_SHA256.equals(hex.toString())) {
                        verified = false;
                        return;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        verified = true;
    }

    public static boolean isValid() {
        return verified;
    }
}
