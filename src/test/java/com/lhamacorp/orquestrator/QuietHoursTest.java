package com.lhamacorp.orquestrator;

import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class QuietHoursTest {

    private static Clock at(String utcTime) {
        return Clock.fixed(Instant.parse("2026-01-01T" + utcTime + ":00Z"), ZoneOffset.UTC);
    }

    private static QuietHours night() {
        return QuietHours.fromLabels(Map.of("quiet-hours", "22:00-06:00", "quiet-timezone", "UTC")).orElseThrow();
    }

    @Test
    void crossesMidnight() {
        assertTrue(night().isActive(at("23:30")));
        assertTrue(night().isActive(at("02:00")));
        assertTrue(night().isActive(at("22:00")));
        assertFalse(night().isActive(at("06:00")));
        assertFalse(night().isActive(at("12:00")));
    }

    @Test
    void sameDayWindow() {
        var q = QuietHours.fromLabels(Map.of("quiet-hours", "01:00-05:00", "quiet-timezone", "UTC")).orElseThrow();
        assertTrue(q.isActive(at("03:00")));
        assertFalse(q.isActive(at("05:00")));
        assertFalse(q.isActive(at("23:00")));
    }

    @Test
    void respectsTimezone() {
        var q = QuietHours.fromLabels(Map.of("quiet-hours", "22:00-06:00", "quiet-timezone", "America/Sao_Paulo")).orElseThrow();
        assertEquals(ZoneId.of("America/Sao_Paulo"), q.zone());
        assertTrue(q.isActive(at("02:00")));   // 23:00 local
        assertFalse(q.isActive(at("12:00")));  // 09:00 local
    }

    @Test
    void defaultsAndAbsence() {
        assertEquals(1, night().replicas());
        assertTrue(QuietHours.fromLabels(Map.of()).isEmpty());
        assertEquals(2, QuietHours.fromLabels(Map.of("quiet-hours", "22:00-06:00", "quiet-replicas", "2")).orElseThrow().replicas());
    }

    @Test
    void invalidWindowRejected() {
        assertThrows(IllegalArgumentException.class, () -> QuietHours.fromLabels(Map.of("quiet-hours", "nonsense")));
    }
}
