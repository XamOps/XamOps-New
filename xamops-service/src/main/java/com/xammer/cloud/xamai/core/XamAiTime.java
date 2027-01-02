package com.xammer.cloud.xamai.core;

import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.Map;

/**
 * "Today" for one XamAI answer, in the user's time zone. The zone comes from the browser and travels to each tool as
 * the reserved argument {@link #ZONE_ARG}, which {@link XamAiService} adds to every tool call and the model never
 * sees in a schema. An unknown or missing zone falls back to UTC, so the server's own clock zone never decides it.
 */
public final class XamAiTime {

    /** Reserved tool argument carrying the user's IANA time zone, e.g. "Asia/Kolkata". */
    public static final String ZONE_ARG = "__xamaiZone";

    private XamAiTime() {}

    /** The zone named by {@code id}, or UTC when it is blank or not a valid IANA id. */
    public static ZoneId zone(String id) {
        if (id == null || id.isBlank() || id.length() > 64) {
            return ZoneId.of("UTC");
        }
        try {
            return ZoneId.of(id.trim());
        } catch (DateTimeException e) {
            return ZoneId.of("UTC");
        }
    }

    public static ZoneId zone(Map<String, Object> args) {
        Object raw = args == null ? null : args.get(ZONE_ARG);
        return zone(raw == null ? null : raw.toString());
    }

    public static LocalDate today(Map<String, Object> args) {
        return LocalDate.now(zone(args));
    }

    public static YearMonth thisMonth(Map<String, Object> args) {
        return YearMonth.now(zone(args));
    }
}
