package com.bakicode.antiespfreecam.config;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;

import java.util.Map;

/**
 * Clean bilingual ({@code en} / {@code vi}) message catalog using {@code &#RRGGBB} hex color
 * formatting via Adventure's {@link LegacyComponentSerializer}. Strictly contains zero emojis.
 */
public final class MessageService {

    private static final LegacyComponentSerializer HEX_AMPERSAND_SERIALIZER =
            LegacyComponentSerializer.builder()
                    .character('&')
                    .hexCharacter('#')
                    .hexColors()
                    .build();

    private static final String PREFIX = "&#38BDF8[VFESP] &#E2E8F0";

    private static final Map<String, String> EN = Map.ofEntries(
            Map.entry("no_permission", PREFIX + "&#F87171You do not have permission to run this command."),
            Map.entry("usage", PREFIX + "&#94A3B8Usage: &#F8FAFC/vfesp <status|doctor|stats|reload|toggle <world>>"),
            Map.entry("reloaded", PREFIX + "&#4ADE80Configuration reloaded successfully &#94A3B8(ESP=%esp%, Freecam=%freecam%, MetadataSpoof=%spoof%, Lang=%lang%)."),
            Map.entry("world_not_found", PREFIX + "&#F87171World not found: &#F8FAFC%world%"),
            Map.entry("world_disabled", PREFIX + "&#FBBF24Anti-ESP/Freecam disabled in world &#F8FAFC%world%&#FBBF24. Restored hidden entities."),
            Map.entry("world_enabled", PREFIX + "&#4ADE80Anti-ESP/Freecam enabled in world &#F8FAFC%world%&#4ADE80."),
            Map.entry("status_header", "&#38BDF8--- AntiESPFreecam v%version% Status ---"),
            Map.entry("status_engines", "&#94A3B8Engines: &#F8FAFCESP=%esp% &#94A3B8| &#F8FAFCFreecam=%freecam% &#94A3B8| &#F8FAFCMetadataSpoof=%spoof%"),
            Map.entry("status_pe", "&#94A3B8PacketEvents: &#F8FAFC%pe_state% &#94A3B8(v%pe_version%, protocol %pe_server%, listeners=%listeners%)"),
            Map.entry("status_culling", "&#94A3B8Culling: &#F8FAFCHidden=%hidden% &#94A3B8| &#F8FAFCObservers=%observers% &#94A3B8| &#F8FAFCTracked=%tracked%"),
            Map.entry("status_perf", "&#94A3B8Performance: &#F8FAFC%raycasts_sec% raycasts/s &#94A3B8| &#F8FAFCAvgScan=%avg_us% us &#94A3B8| &#F8FAFCThrottle=%throttle% (%interval%t, %mspt% mspt)"),
            Map.entry("stats_header", "&#38BDF8--- AntiESPFreecam Runtime Telemetry ---"),
            Map.entry("stats_cache", "&#94A3B8WorldBlockCache: &#F8FAFCChunks=%chunks% &#94A3B8| &#F8FAFCSections=%sections% &#94A3B8| &#F8FAFCDirty=%dirty%"),
            Map.entry("stats_rays", "&#94A3B8VoxelDDA: &#F8FAFCTotalRays=%total_rays% &#94A3B8| &#F8FAFCRate=%raycasts_sec%/s &#94A3B8| &#F8FAFCAvgScan=%avg_us% us (%total_scans% scans)"),
            Map.entry("stats_cull", "&#94A3B8Anti-ESP: &#F8FAFCHiddenPairs=%hidden% &#94A3B8| &#F8FAFCCombatGrace=%combat% players &#94A3B8| &#F8FAFCMinHideDist=%min_dist%m"),
            Map.entry("stats_throttle", "&#94A3B8MSPT Throttle: &#F8FAFC%throttle% &#94A3B8(interval=%interval%t, mspt=%mspt%ms, playerPriority=%priority%)"),
            Map.entry("doctor_header", "&#38BDF8--- AntiESPFreecam Doctor ---"),
            Map.entry("doctor_pe", "&#94A3B8[1] PacketEvents 2.x: %status% &#94A3B8(v%pe_version%, listeners=%listeners%)"),
            Map.entry("doctor_hooks", "&#94A3B8[2] Coexistence Hooks: &#F8FAFCVNIAC=%vniac% &#94A3B8| &#F8FAFCAntiXag=%antixag% &#94A3B8| &#F8FAFCFloodgate=%floodgate% &#94A3B8| &#F8FAFCViaVersion=%viaversion%"),
            Map.entry("doctor_safety", "&#94A3B8[3] PvP Safety: &#F8FAFCminHide=%min_dist%m &#94A3B8| &#F8FAFCcombatGrace=%grace%t &#94A3B8| &#F8FAFCpeekLead=%peek%ms"),
            Map.entry("doctor_worlds", "&#94A3B8[4] Blocked Worlds: &#F8FAFC%worlds%"),
            Map.entry("freecam_alert", PREFIX + "&#FBBF24%player% &#E2E8F0flagged &#F87171%check% &#94A3B8(%detail%, VL=%vl%)"),
            Map.entry("freecam_kick", "&#F87171Disconnected: Illegal interaction detected (%check%).")
    );

    private static final Map<String, String> VI = Map.ofEntries(
            Map.entry("no_permission", PREFIX + "&#F87171Ban khong co quyen su dung lenh nay."),
            Map.entry("usage", PREFIX + "&#94A3B8Cach dung: &#F8FAFC/vfesp <status|doctor|stats|reload|toggle <world>>"),
            Map.entry("reloaded", PREFIX + "&#4ADE80Da tai lai cau hinh thanh cong &#94A3B8(ESP=%esp%, Freecam=%freecam%, MetadataSpoof=%spoof%, Lang=%lang%)."),
            Map.entry("world_not_found", PREFIX + "&#F87171Khong tim thay the gioi: &#F8FAFC%world%"),
            Map.entry("world_disabled", PREFIX + "&#FBBF24Da tat Anti-ESP/Freecam tai the gioi &#F8FAFC%world%&#FBBF24. Da khoi phuc cac entity bi an."),
            Map.entry("world_enabled", PREFIX + "&#4ADE80Da bat Anti-ESP/Freecam tai the gioi &#F8FAFC%world%&#4ADE80."),
            Map.entry("status_header", "&#38BDF8--- Trang thai AntiESPFreecam v%version% ---"),
            Map.entry("status_engines", "&#94A3B8Dong co: &#F8FAFCESP=%esp% &#94A3B8| &#F8FAFCFreecam=%freecam% &#94A3B8| &#F8FAFCMetadataSpoof=%spoof%"),
            Map.entry("status_pe", "&#94A3B8PacketEvents: &#F8FAFC%pe_state% &#94A3B8(v%pe_version%, protocol %pe_server%, listeners=%listeners%)"),
            Map.entry("status_culling", "&#94A3B8An thuc the: &#F8FAFCDangAn=%hidden% &#94A3B8| &#F8FAFCNguoiXem=%observers% &#94A3B8| &#F8FAFCTheoDoi=%tracked%"),
            Map.entry("status_perf", "&#94A3B8Hieu nang: &#F8FAFC%raycasts_sec% raycasts/s &#94A3B8| &#F8FAFCQuetTB=%avg_us% us &#94A3B8| &#F8FAFCThrottle=%throttle% (%interval%t, %mspt% mspt)"),
            Map.entry("stats_header", "&#38BDF8--- Thong so hieu nang AntiESPFreecam ---"),
            Map.entry("stats_cache", "&#94A3B8WorldBlockCache: &#F8FAFCChunks=%chunks% &#94A3B8| &#F8FAFCSections=%sections% &#94A3B8| &#F8FAFCDirty=%dirty%"),
            Map.entry("stats_rays", "&#94A3B8VoxelDDA: &#F8FAFCTongTia=%total_rays% &#94A3B8| &#F8FAFCTocDo=%raycasts_sec%/s &#94A3B8| &#F8FAFCQuetTB=%avg_us% us (%total_scans% luot)"),
            Map.entry("stats_cull", "&#94A3B8Anti-ESP: &#F8FAFCDangAn=%hidden% &#94A3B8| &#F8FAFCCombatGrace=%combat% nguoi choi &#94A3B8| &#F8FAFCMinHideDist=%min_dist%m"),
            Map.entry("stats_throttle", "&#94A3B8Dieu tiet MSPT: &#F8FAFC%throttle% &#94A3B8(chuKy=%interval%t, mspt=%mspt%ms, uuTienPlayer=%priority%)"),
            Map.entry("doctor_header", "&#38BDF8--- Kiem tra he thong AntiESPFreecam ---"),
            Map.entry("doctor_pe", "&#94A3B8[1] PacketEvents 2.x: %status% &#94A3B8(v%pe_version%, listeners=%listeners%)"),
            Map.entry("doctor_hooks", "&#94A3B8[2] Tuong thich plugin: &#F8FAFCVNIAC=%vniac% &#94A3B8| &#F8FAFCAntiXag=%antixag% &#94A3B8| &#F8FAFCFloodgate=%floodgate% &#94A3B8| &#F8FAFCViaVersion=%viaversion%"),
            Map.entry("doctor_safety", "&#94A3B8[3] An toan PvP: &#F8FAFCminHide=%min_dist%m &#94A3B8| &#F8FAFCcombatGrace=%grace%t &#94A3B8| &#F8FAFCpeekLead=%peek%ms"),
            Map.entry("doctor_worlds", "&#94A3B8[4] The gioi dang tat: &#F8FAFC%worlds%"),
            Map.entry("freecam_alert", PREFIX + "&#FBBF24%player% &#E2E8F0vi pham &#F87171%check% &#94A3B8(%detail%, VL=%vl%)"),
            Map.entry("freecam_kick", "&#F87171Ngat ket noi: Phat hien tuong tac bat hop phap (%check%).")
    );

    private MessageService() {
        throw new AssertionError("Utility class");
    }

    public static String raw(String language, String key) {
        Map<String, String> catalog = "vi".equalsIgnoreCase(language) ? VI : EN;
        return catalog.getOrDefault(key, EN.getOrDefault(key, key));
    }

    public static String formatRaw(String language, String key, Object... pairs) {
        String template = raw(language, key);
        if (pairs != null) {
            for (int i = 0; i + 1 < pairs.length; i += 2) {
                String token = "%" + pairs[i] + "%";
                String replacement = String.valueOf(pairs[i + 1]);
                template = template.replace(token, replacement);
            }
        }
        return template;
    }

    public static Component component(String language, String key, Object... pairs) {
        return colorize(formatRaw(language, key, pairs));
    }

    public static Component colorize(String text) {
        if (text == null || text.isEmpty()) {
            return Component.empty();
        }
        return HEX_AMPERSAND_SERIALIZER.deserialize(text);
    }

    public static String plain(String language, String key, Object... pairs) {
        return PlainTextComponentSerializer.plainText().serialize(component(language, key, pairs));
    }
}
