package com.smartbooking.notifications;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class EmailTemplatesTest {

    private static final ZoneId LONDON = ZoneId.of("Europe/London");
    private static final ZoneId NEW_YORK = ZoneId.of("America/New_York");

    @Test
    void namesTheOffsetInForceAtThatInstantSoDstIsExplicit() {
        // London changes from BST to GMT at 02:00 local on 25 Oct 2026.
        assertThat(EmailTemplates.range(Instant.parse("2026-10-24T09:00:00Z"), Instant.parse("2026-10-24T10:00:00Z"),
                LONDON)).isEqualTo("Sat 24 Oct 2026, 10:00–11:00 GMT+01:00 (Europe/London)");
        assertThat(EmailTemplates.range(Instant.parse("2026-10-26T10:00:00Z"), Instant.parse("2026-10-26T11:00:00Z"),
                LONDON)).isEqualTo("Mon 26 Oct 2026, 10:00–11:00 GMT (Europe/London)");
        assertThat(EmailTemplates.time(Instant.parse("2026-07-01T16:00:00Z"), NEW_YORK))
                .isEqualTo("Wed 1 Jul 2026, 12:00 GMT-04:00 (America/New_York)");
    }

    @Test
    void repeatsTheDateWhenARangeCrossesMidnight() {
        assertThat(EmailTemplates.range(Instant.parse("2026-11-02T22:00:00Z"), Instant.parse("2026-11-03T01:00:00Z"),
                LONDON)).isEqualTo("Mon 2 Nov 2026, 22:00–Tue 3 Nov 2026, 01:00 GMT (Europe/London)");
    }

    @Test
    void linkEmailsStateHowLongTheLinkWorks() {
        EmailTemplates.Recipient ana = new EmailTemplates.Recipient(UUID.randomUUID(), "ana@example.test", "Ana");
        assertThat(EmailTemplates.verifyEmail(ana, "https://app/verify", Duration.ofHours(24)).body())
                .contains("https://app/verify").contains("expires in 24 hours");
        assertThat(EmailTemplates.resetPassword(ana, "https://app/reset", Duration.ofHours(1)).body())
                .contains("expires in 1 hour").contains("If you did not ask for this");
        assertThat(EmailTemplates.resetPassword(ana, "https://app/reset", Duration.ofMinutes(30)).body())
                .contains("expires in 30 minutes");
    }
}
