package io.opennoodoe.app;

import java.net.URLEncoder;
import java.util.regex.Pattern;

/**
 * How to reach the author and how to donate. The values come from BuildConfig, which reads them from contacto.properties next to
 * the Gradle project when the APK is built (a local file, not in the repository). A build without that file has none of them,
 * and the app sends people to the web page instead.
 */
final class Contact {
    private Contact() {}

    /** Telegram apps that take a shared file: the official one (Google Play and telegram.org) and Telegram X. */
    static final String[] TELEGRAM_APPS = {"org.telegram.messenger", "org.telegram.messenger.web", "org.thunderdog.challegram"};

    private static final Pattern TELEGRAM_USER = Pattern.compile("[A-Za-z][A-Za-z0-9_]{4,31}");
    private static final Pattern EMAIL = Pattern.compile("[^@\\s\"<>]+@[^@\\s\"<>]+\\.[A-Za-z]{2,}");

    static String telegram() { return validTelegram(BuildConfig.CONTACT_TELEGRAM) ? BuildConfig.CONTACT_TELEGRAM : null; }

    static String email() { return validEmail(BuildConfig.CONTACT_EMAIL) ? BuildConfig.CONTACT_EMAIL : null; }

    static String paypal() { return validEmail(BuildConfig.CONTACT_PAYPAL) ? BuildConfig.CONTACT_PAYPAL : null; }

    static boolean validTelegram(String user) { return user != null && TELEGRAM_USER.matcher(user).matches(); }

    static boolean validEmail(String address) { return address != null && EMAIL.matcher(address).matches(); }

    /** The link that opens the chat in the Telegram app (or its web page when Telegram is not installed). */
    static String telegramUrl(String user) { return "https://t.me/" + user; }

    /** PayPal's donate page for that account, in euros, the amount left to the donor (the same link as the button of the web). */
    static String donateUrl(String paypal) {
        String account;
        try {
            account = URLEncoder.encode(paypal, "UTF-8");   // the Charset variant only exists from Android 13
        } catch (java.io.UnsupportedEncodingException never) {
            throw new IllegalStateException(never);
        }
        return "https://www.paypal.com/donate/?business=" + account + "&item_name=iBDoe&no_recurring=0&currency_code=EUR";
    }
}
