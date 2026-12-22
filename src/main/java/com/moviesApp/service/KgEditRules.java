package com.moviesApp.service;

import java.net.URI;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Pure rules of the knowledge-graph editor (no database or network access, so unit-testable). */
final class KgEditRules {

    /** Properties with their own editor field, or bookkeeping: never editable as free metadata. */
    static final Set<String> RESERVED_KEYS = Set.of(
            "name", "iri", "text", "description", "definition", "aliases", "forEntity",
            "sourceLabel", "nodeType", "csvTables", "inferredBy", "inferred", "via");

    private static final Pattern REASONING = Pattern.compile("(?is)<reasoning>(.*?)(?:</reasoning>|$)");

    private KgEditRules() {}

    /** "works for" -> WORKS_FOR. Rejects empty names and the structural HAS_CHUNK link. */
    static String relationType(String raw) {
        String type = raw == null ? "" : raw.strip().toUpperCase()
                .replaceAll("[^\\p{L}\\p{N}]+", "_")
                .replaceAll("^_+|_+$", "");
        if (type.isEmpty() || !Character.isLetter(type.charAt(0))) {
            throw new IllegalArgumentException("A relation type must start with a letter");
        }
        if (type.equals("HAS_CHUNK")) throw new IllegalArgumentException("HAS_CHUNK links are managed by the builder");
        return type;
    }

    /** Entity names: whitespace collapsed, 1..200 characters, no control characters. */
    static String entityName(String raw) {
        String name = raw == null ? "" : raw.strip().replaceAll("\\s+", " ");
        if (name.isEmpty()) throw new IllegalArgumentException("An entity needs a name");
        if (name.length() > 200) throw new IllegalArgumentException("An entity name can have at most 200 characters");
        if (name.chars().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("An entity name cannot contain control characters");
        }
        return name;
    }

    /** Optional entity type used as an extra node label: "" when blank, else a safe identifier. */
    static String entityType(String raw) {
        String type = raw == null ? "" : raw.strip().replaceAll("[^\\p{L}\\p{N}]+", "_").replaceAll("^_+|_+$", "");
        if (type.isEmpty()) return "";
        if (!Character.isLetter(type.charAt(0))) throw new IllegalArgumentException("A type must start with a letter");
        if (Set.of("kgnode", "chunk", "section").contains(type.toLowerCase())) {
            throw new IllegalArgumentException("'" + type + "' is reserved by the builder");
        }
        return type;
    }

    /** Blank clears the IRI; anything else must be an absolute http(s) or urn IRI. */
    static String iri(String raw) {
        String value = raw == null ? "" : raw.strip();
        if (value.isEmpty()) return "";
        if (!value.matches("(?i)(https?://|urn:)[^\\s<>\"{}|\\\\^`]+")) {
            throw new IllegalArgumentException("An IRI must start with http://, https:// or urn: and contain no spaces");
        }
        URI.create(value.replaceAll("[^\\x00-\\x7F]", "a"));
        return value;
    }

    /**
     * The value to store for an edited property. Imported numbers and booleans stay numbers and booleans
     * (queries add them up); text such as "007" that would change when read as a number stays text.
     */
    static Object typed(String value, Object previous) {
        if (previous instanceof String) return value;
        if (value.equals("true") || value.equals("false")) return Boolean.valueOf(value);
        try {
            long number = Long.parseLong(value);
            if (Long.toString(number).equals(value)) return number;
        } catch (NumberFormatException ignored) {
            // not a whole number
        }
        if (value.matches("-?(0|[1-9]\\d*)\\.\\d+")) return Double.valueOf(value);
        return value;
    }

    /** The property changes to apply with {@code SET n += $changes}; a null value removes the key. */
    static Map<String, Object> propertyChanges(Map<String, Object> set, List<String> remove, Map<String, Object> current) {
        Map<String, Object> changes = new LinkedHashMap<>();
        if (remove != null) {
            for (String key : remove) changes.put(editableKey(key), null);
        }
        if (set != null) {
            set.forEach((key, value) -> {
                String k = editableKey(key);
                String v = value == null ? "" : String.valueOf(value).strip();
                changes.put(k, v.isEmpty() ? null : typed(v, current.get(k)));
            });
        }
        return changes;
    }

    private static String editableKey(String raw) {
        String key = raw == null ? "" : raw.strip();
        if (key.isEmpty()) throw new IllegalArgumentException("A property name must not be empty");
        if (RESERVED_KEYS.contains(key)) throw new IllegalArgumentException("'" + key + "' can't be edited as metadata");
        return key;
    }

    /** Splits the model's reply into the answer and its optional reasoning summary. */
    static String[] splitReasoning(String reply) {
        String text = reply == null ? "" : reply;
        Matcher m = REASONING.matcher(text);
        if (!m.find()) return new String[]{text.strip(), ""};
        String answer = (text.substring(0, m.start()) + text.substring(m.end())).strip();
        String reasoning = m.group(1).strip();
        return new String[]{answer, reasoning.matches("(?i)[-*• ]*NONE\\.?") ? "" : reasoning};
    }
}
