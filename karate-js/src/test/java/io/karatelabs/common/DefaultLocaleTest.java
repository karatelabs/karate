package io.karatelabs.common;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Locale;

import static org.junit.jupiter.api.Assertions.assertEquals;

class DefaultLocaleTest {

    private Locale saved;

    @BeforeEach
    void setUp() {
        saved = Locale.getDefault();
    }

    @AfterEach
    void tearDown() {
        Locale.setDefault(saved);
    }

    @Test
    void testContentTypeAndExtensionMatchOnATurkishJvm() {
        // Turkish lower-cases I to a dotless ı
        Locale.setDefault(Locale.forLanguageTag("tr-TR"));
        assertEquals(ResourceType.JSON, ResourceType.fromContentType("APPLICATION/JSON"));
        assertEquals(ResourceType.GIF, ResourceType.fromFileExtension("PIC.GIF"));
    }

    @Test
    void testIdStringOnATurkishJvm() {
        Locale.setDefault(Locale.forLanguageTag("tr-TR"));
        assertEquals("login-is-valid", StringUtils.toIdString("LOGIN IS VALID"));
    }

    @Test
    void testFileSizeOnAGermanJvm() {
        // German formats a decimal with a comma
        Locale.setDefault(Locale.GERMANY);
        assertEquals("1.5 KB", StringUtils.formatFileSize(1536));
        assertEquals("1.5 MB", StringUtils.formatFileSize(1536 * 1024));
    }

}
