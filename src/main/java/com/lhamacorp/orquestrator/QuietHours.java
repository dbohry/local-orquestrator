package com.lhamacorp.orquestrator;

import java.time.Clock;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.Map;
import java.util.Optional;

/**
 * A daily time window (e.g. night) during which a service is pinned to a fixed replica count.
 * The window may cross midnight ("22:00-06:00"). Start is inclusive, end is exclusive.
 */
public record QuietHours(LocalTime start, LocalTime end, int replicas, ZoneId zone) {

    public boolean isActive(Clock clock) {
        LocalTime now = LocalTime.now(clock.withZone(zone));
        if (start.equals(end)) return false;
        if (start.isBefore(end)) {
            return !now.isBefore(start) && now.isBefore(end);
        }
        return !now.isBefore(start) || now.isBefore(end);
    }

    /**
     * Labels: {@code quiet-hours=HH:mm-HH:mm}, optional {@code quiet-replicas} (default 1)
     * and {@code quiet-timezone} (IANA id, default: system zone).
     */
    public static Optional<QuietHours> fromLabels(Map<String, String> labels) {
        String window = labels.get("quiet-hours");
        if (window == null || window.isBlank()) return Optional.empty();

        String[] parts = window.trim().split("-");
        if (parts.length != 2) {
            throw new IllegalArgumentException("Invalid quiet-hours '" + window + "', expected HH:mm-HH:mm");
        }
        int replicas = Integer.parseInt(labels.getOrDefault("quiet-replicas", "1"));
        if (replicas < 0) throw new IllegalArgumentException("quiet-replicas must be >= 0");
        ZoneId zone = Optional.ofNullable(labels.get("quiet-timezone")).map(ZoneId::of).orElseGet(ZoneId::systemDefault);

        return Optional.of(new QuietHours(LocalTime.parse(parts[0].trim()), LocalTime.parse(parts[1].trim()), replicas, zone));
    }
}
