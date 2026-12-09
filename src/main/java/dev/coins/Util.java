package dev.coins;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextColor;

import java.math.BigDecimal;
import java.util.OptionalDouble;
import java.util.regex.Pattern;

public final class Util {
    /** The damp yellow used for coin amounts. */
    public static final TextColor COIN = TextColor.color(0xC9B458);
    /** Practical "infinite" cap (keeps double precision sane). */
    public static final double MAX = 1_000_000_000_000_000D;
    private static final Pattern NUMBER = Pattern.compile("\\d+(\\.\\d+)?|\\.\\d+");

    private Util() {}

    public static double round(double v) {
        return Math.round(v * 100.0D) / 100.0D;
    }

    /** 10000 -> "10 000", 10.5 -> "10.5" */
    public static String fmt(double v) {
        String plain = BigDecimal.valueOf(round(v)).stripTrailingZeros().toPlainString();
        String intPart = plain;
        String frac = "";
        int dot = plain.indexOf('.');
        if (dot >= 0) {
            intPart = plain.substring(0, dot);
            frac = plain.substring(dot);
        }
        StringBuilder sb = new StringBuilder();
        int n = intPart.length();
        for (int i = 0; i < n; i++) {
            sb.append(intPart.charAt(i));
            int left = n - 1 - i;
            if (left > 0 && left % 3 == 0) sb.append(' ');
        }
        return sb + frac;
    }

    /** Parses "100", "10.5", "10,5", "10k", "1.5m", "2b", "3t". */
    public static OptionalDouble parse(String raw) {
        if (raw == null) return OptionalDouble.empty();
        String s = raw.trim().toLowerCase().replace(" ", "").replace("_", "").replace("$", "").replace(',', '.');
        if (s.isEmpty()) return OptionalDouble.empty();
        double mul = 1;
        char last = s.charAt(s.length() - 1);
        switch (last) {
            case 'k' -> mul = 1e3;
            case 'm' -> mul = 1e6;
            case 'b' -> mul = 1e9;
            case 't' -> mul = 1e12;
            default -> { }
        }
        if (mul != 1) s = s.substring(0, s.length() - 1);
        if (!NUMBER.matcher(s).matches()) return OptionalDouble.empty();
        try {
            double v = Double.parseDouble(s) * mul;
            if (Double.isNaN(v) || Double.isInfinite(v) || v < 0 || v > MAX) return OptionalDouble.empty();
            return OptionalDouble.of(round(v));
        } catch (NumberFormatException ex) {
            return OptionalDouble.empty();
        }
    }

    public static Component coins(double v) {
        return Component.text(fmt(v) + " coins", COIN);
    }
}
