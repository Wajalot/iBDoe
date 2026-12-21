package io.opennoodoe.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.nio.file.Files;
import java.nio.file.Paths;

import org.junit.Test;

public class ContactTest {

    @Test
    public void telegramUsersAndAddressesAreChecked() {
        assertTrue(Contact.validTelegram("ejemplo_ibdoe"));
        assertFalse(Contact.validTelegram("abc"));            // Telegram asks for 5 characters at least
        assertFalse(Contact.validTelegram("1ejemplo"));       // and a letter first
        assertFalse(Contact.validTelegram("@ejemplo_ibdoe")); // the @ is not part of it
        assertFalse(Contact.validTelegram("con espacio"));
        assertFalse(Contact.validTelegram(""));
        assertFalse(Contact.validTelegram(null));
        assertTrue(Contact.validEmail("alguien@example.com"));
        assertFalse(Contact.validEmail("alguien@example"));
        assertFalse(Contact.validEmail("al\"guien@example.com"));
        assertFalse(Contact.validEmail(""));
    }

    @Test
    public void theLinksOpenTelegramAndPaypalDonations() {
        assertEquals("https://t.me/ejemplo_ibdoe", Contact.telegramUrl("ejemplo_ibdoe"));
        assertEquals("https://www.paypal.com/donate/?business=alguien%40example.com&item_name=iBDoe&no_recurring=0&currency_code=EUR",
                Contact.donateUrl("alguien@example.com"));
    }

    @Test
    public void theContactFileStaysOutOfThePublicRepository() throws Exception {
        String ignored = new String(Files.readAllBytes(Paths.get("../../../../.gitignore")), "UTF-8");
        assertTrue(ignored.contains("app/opennoodoe-fork/android/contacto.properties"));
    }
}
