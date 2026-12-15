package cn.team.integration.business.assets;

import java.math.BigDecimal;
import java.util.Collection;
import java.util.Map;

final class Fields {
    private Fields() {}

    static String text(Map<String,Object> fields, String... keys) {
        for (String key : keys) {
            Object value = fields.get(key);
            if (value == null) continue;
            if (!(value instanceof String s)) throw new IllegalArgumentException(key + " must be a string");
            s = s.trim();
            if (!s.isEmpty()) return s;
        }
        return null;
    }

    static Integer positiveInteger(Map<String,Object> fields, String... keys) {
        for (String key : keys) {
            Object value = fields.get(key);
            if (value == null) continue;
            BigDecimal number = decimal(value, key);
            if (number.signum() <= 0 || number.stripTrailingZeros().scale() > 0)
                throw new IllegalArgumentException(key + " must be a positive integer");
            try {
                return number.intValueExact();
            } catch (ArithmeticException e) {
                throw new IllegalArgumentException(key + " must be a positive integer", e);
            }
        }
        return null;
    }

    static Object value(Map<String,Object> fields, String... keys) {
        for (String key : keys) {
            Object value = fields.get(key);
            if (value != null) return value;
        }
        return null;
    }

    static BigDecimal positiveAmount(Object value, String name) {
        if (value == null) throw new IllegalArgumentException("Missing " + name);
        BigDecimal amount = decimal(value, name);
        if (amount.signum() <= 0) throw new IllegalArgumentException(name + " must be positive");
        return amount;
    }

    private static BigDecimal decimal(Object value, String name) {
        if (!(value instanceof Number) && !(value instanceof String))
            throw new IllegalArgumentException(name + " must be a number");
        try {
            BigDecimal number = new BigDecimal(value.toString().trim());
            if (number.signum() <= 0) throw new IllegalArgumentException(name + " must be positive");
            return number;
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(name + " must be a number", e);
        }
    }

    static boolean empty(Object value) {
        if (value == null) return true;
        if (value instanceof String s) return s.isBlank();
        if (value instanceof Map<?,?> map) return map.isEmpty();
        if (value instanceof Collection<?> collection) return collection.isEmpty();
        return false;
    }
}
