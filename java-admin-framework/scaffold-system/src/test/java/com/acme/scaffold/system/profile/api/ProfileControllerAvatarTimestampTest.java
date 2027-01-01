package com.acme.scaffold.system.profile.api;

import java.time.LocalDateTime;
import java.util.Locale;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ProfileControllerAvatarTimestampTest {

    @Test
    void avatarTimestampShouldUseAsciiDigitsUnderNonAsciiDefaultLocale() {
        Locale original = Locale.getDefault();
        try {
            Locale.setDefault(new Locale("ar", "EG"));
            assertEquals("20261228130509",
                    ProfileController.avatarTimestamp(LocalDateTime.of(2026, 12, 28, 13, 5, 9)));
        } finally {
            Locale.setDefault(original);
        }
    }
}
