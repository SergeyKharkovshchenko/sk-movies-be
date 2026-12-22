package com.moviesApp.service;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

class KgEditRulesTest {

    @Test
    void relationTypesAreNormalised() {
        assertEquals("WORKS_FOR", KgEditRules.relationType(" works for "));
        assertEquals("IS_A", KgEditRules.relationType("is-a`]->()"));
        assertThrows(IllegalArgumentException.class, () -> KgEditRules.relationType("  "));
        assertThrows(IllegalArgumentException.class, () -> KgEditRules.relationType("has chunk"));
    }

    @Test
    void onlyAbsoluteIrisAreAccepted() {
        assertEquals("http://www.wikidata.org/entity/Q8486", KgEditRules.iri(" http://www.wikidata.org/entity/Q8486 "));
        assertEquals("", KgEditRules.iri(""));
        assertThrows(IllegalArgumentException.class, () -> KgEditRules.iri("coffee"));
        assertThrows(IllegalArgumentException.class, () -> KgEditRules.iri("javascript:alert(1)"));
        assertThrows(IllegalArgumentException.class, () -> KgEditRules.iri("http://a b"));
    }

    @Test
    void numbersStayNumbersAndCodesStayText() {
        assertEquals(12L, KgEditRules.typed("12", 10L));
        assertEquals("007", KgEditRules.typed("007", null));
        assertEquals("12", KgEditRules.typed("12", "text before"));
    }

    @Test
    void reservedPropertiesCannotBeChanged() {
        Map<String, Object> changes = KgEditRules.propertyChanges(Map.of("price", "2.5"), List.of("old"), Map.of());
        assertEquals(2.5, changes.get("price"));
        assertNull(changes.get("old"));
        assertThrows(IllegalArgumentException.class,
                () -> KgEditRules.propertyChanges(Map.of("sourceLabel", "x"), null, Map.of()));
    }

    @Test
    void reasoningIsSeparatedFromTheAnswer() {
        assertArrayEquals(new String[]{"Yes.", "- milk"},
                KgEditRules.splitReasoning("Yes.\n<reasoning>- milk</reasoning>"));
        assertArrayEquals(new String[]{"Yes.", "cut off"}, KgEditRules.splitReasoning("Yes. <reasoning>cut off"));
        assertArrayEquals(new String[]{"Plain.", ""}, KgEditRules.splitReasoning("Plain."));
        assertArrayEquals(new String[]{"Direct.", ""},
                KgEditRules.splitReasoning("Direct.\n<reasoning>NONE</reasoning>"));
    }

    @Test
    void entityNamesAreCleaned() {
        assertEquals("peanut butter", KgEditRules.entityName("  peanut \t butter "));
        assertThrows(IllegalArgumentException.class, () -> KgEditRules.entityName("   "));
        assertThrows(IllegalArgumentException.class, () -> KgEditRules.entityName("a".repeat(201)));
        assertThrows(IllegalArgumentException.class, () -> KgEditRules.entityName("a\u0001b"));
    }

    @Test
    void entityTypesBecomeSafeLabels() {
        assertEquals("", KgEditRules.entityType("  "));
        assertEquals("Food_item", KgEditRules.entityType("Food item`)"));
        assertThrows(IllegalArgumentException.class, () -> KgEditRules.entityType("1abc"));
        assertThrows(IllegalArgumentException.class, () -> KgEditRules.entityType("chunk"));
        assertThrows(IllegalArgumentException.class, () -> KgEditRules.entityType("KGNode"));
    }
}
