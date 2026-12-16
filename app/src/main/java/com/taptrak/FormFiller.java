package com.taptrak;

import android.os.Build;
import android.text.InputType;
import android.view.accessibility.AccessibilityNodeInfo;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Picks a plausible value for a text field, so forms that check their input let the crawl through
 * to the screens behind them. The field is judged by its input type, hint, label and id.
 * Secrets and payment details are never filled: those fields are left as they are.
 */
final class FormFiller {

    private FormFiller() {}

    /** Fields that hold secrets or payment details. */
    private static final Pattern NEVER = Pattern.compile(
            "password|passcode|passwort|mot de passe|\\bpin\\b|\\botp\\b|one.?time|verification code"
                    + "|security code|\\bcode\\b|cvv|cvc|card number|credit card|debit card|expiry|iban|swift"
                    + "|routing|account number|sort code|\\bssn\\b|social security|passport|tax id");
    /** A hint that shows the expected format: "6XX XXX XXX", "+1 (###) ###-####". */
    private static final Pattern MASK = Pattern.compile("^[+0-9Xx#*_\\s().\\-]{6,}$");

    private static final Object[][] BY_WORD = {
            {"e-?mail|courriel|correo", "test.user@example.com"},
            {"phone|mobile|t[ée]l[ée]phone|\\btel\\b|whatsapp|msisdn|cell", "5551234567"},
            {"amount|price|montant|monto|\\bsum\\b|total|budget|cost|fee|salary|income", "1000"},
            {"quantity|\\bqty\\b|how many|number of|count", "2"},
            {"\\bage\\b", "30"},
            {"\\byear\\b", "2025"},
            {"birth|\\bdob\\b|date", "01/01/1990"},
            {"\\btime\\b|heure|hour", "10:30"},
            {"url|website|web site|\\blink\\b|site web", "https://example.com"},
            {"first.?name|given.?name|pr[ée]nom", "Alex"},
            {"last.?name|surname|family.?name|\\bnom de famille\\b", "Tester"},
            {"user.?name|handle|pseudo", "tester01"},
            {"full.?name|\\bname\\b|\\bnom\\b|nombre|contact", "Alex Tester"},
            {"zip|postal|post.?code|code postal", "12345"},
            {"city|town|ville|ciudad", "Springfield"},
            {"state|province|region", "Ontario"},
            {"country|pays", "Canada"},
            {"address|street|adresse|direcci", "1 Main Street"},
            {"company|organi[sz]ation|employer|business", "Example Ltd"},
            {"search|find|query|look for|recherch|buscar", "a"},
            {"note|comment|description|message|\\bbio\\b|about|memo|reason|feedback|details", "Test note"},
            {"title|label|category|tag|item", "Test item"},
    };

    /** The value to type, or null to leave the field alone. */
    static String valueFor(AccessibilityNodeInfo field, String label) {
        if (field.isPassword()) return null;
        String hint = "";
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && field.getHintText() != null) {
            hint = field.getHintText().toString().trim();
        }
        String desc = field.getContentDescription() == null ? "" : field.getContentDescription().toString();
        String id = field.getViewIdResourceName() == null ? "" : field.getViewIdResourceName();
        id = id.substring(id.indexOf('/') + 1).replace('_', ' ');
        String words = (hint + " " + desc + " " + id + " " + (label == null ? "" : label))
                .toLowerCase(Locale.ROOT);
        if (NEVER.matcher(words).find()) return null;

        if (MASK.matcher(hint).matches() && hint.matches(".*[Xx#*_].*")) return fromMask(hint);

        int type = field.getInputType();
        int cls = type & InputType.TYPE_MASK_CLASS;
        int variation = type & InputType.TYPE_MASK_VARIATION;
        if (cls == InputType.TYPE_CLASS_TEXT) {
            if (variation == InputType.TYPE_TEXT_VARIATION_PASSWORD
                    || variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
                    || variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD) return null;
            if (variation == InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
                    || variation == InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS) return "test.user@example.com";
            if (variation == InputType.TYPE_TEXT_VARIATION_URI) return "https://example.com";
            if (variation == InputType.TYPE_TEXT_VARIATION_PERSON_NAME) return "Alex Tester";
            if (variation == InputType.TYPE_TEXT_VARIATION_POSTAL_ADDRESS) return "1 Main Street";
        }
        for (Object[] rule : BY_WORD) {
            if (Pattern.compile((String) rule[0]).matcher(words).find()) {
                String v = (String) rule[1];
                // A number-only field gets a number, whatever its label suggests.
                if (cls == InputType.TYPE_CLASS_NUMBER && !v.matches("[0-9.]+")) return "100";
                return v;
            }
        }
        if (cls == InputType.TYPE_CLASS_NUMBER) {
            return (type & InputType.TYPE_NUMBER_VARIATION_PASSWORD) != 0 ? null : "100";
        }
        if (cls == InputType.TYPE_CLASS_PHONE) return "5551234567";
        if (cls == InputType.TYPE_CLASS_DATETIME) return "01/01/2025";
        return "Test";
    }

    /** Fills the placeholders of a format hint with digits, keeping its own digits. */
    static String fromMask(String mask) {
        StringBuilder out = new StringBuilder();
        int d = 1;
        Matcher m = Pattern.compile("[0-9Xx#*_+]").matcher(mask);
        while (m.find()) {
            char c = m.group().charAt(0);
            if (Character.isDigit(c) || c == '+') out.append(c);
            else { out.append((char) ('0' + d)); d = d % 9 + 1; }
        }
        return out.toString();
    }
}
