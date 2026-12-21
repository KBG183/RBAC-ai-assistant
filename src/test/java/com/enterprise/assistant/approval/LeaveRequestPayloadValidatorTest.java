package com.enterprise.assistant.approval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.math.BigDecimal;
import org.junit.jupiter.api.Test;

class LeaveRequestPayloadValidatorTest {
    @Test
    void parsesValidPayloadAndSanitizesReasonControlChars() {
        LeaveRequestPayload parsed = LeaveRequestPayloadValidator.parseAndValidate(
                "{\"leaveYear\":2026,\"days\":1.5,\"reason\":\"Family\\n\\tevent\"}");

        assertEquals(2026, parsed.leaveYear());
        assertEquals(new BigDecimal("1.50"), parsed.days());
        assertEquals("Family  event", parsed.reason());
    }

    @Test
    void rejectsUnknownAndIdentityKeys() {
        assertThrows(IllegalArgumentException.class, () ->
                LeaveRequestPayloadValidator.parseAndValidate(
                        "{\"leaveYear\":2026,\"days\":1,\"userId\":99}"));
        assertThrows(IllegalArgumentException.class, () ->
                LeaveRequestPayloadValidator.parseAndValidate(
                        "{\"leaveYear\":2026,\"days\":1,\"UserID\":99}"));
        assertThrows(IllegalArgumentException.class, () ->
                LeaveRequestPayloadValidator.parseAndValidate(
                        "{\"leaveYear\":2026,\"days\":1,\"onBehalfOf\":\"bob\"}"));
    }

    @Test
    void rejectsDuplicateJsonKeysAndTrailingTokens() {
        assertThrows(IllegalArgumentException.class, () ->
                LeaveRequestPayloadValidator.parseAndValidate(
                        "{\"leaveYear\":2026,\"leaveYear\":2025,\"days\":1}"));
        assertThrows(IllegalArgumentException.class, () ->
                LeaveRequestPayloadValidator.parseAndValidate(
                        "{\"leaveYear\":2026,\"days\":1} extra"));
    }

    @Test
    void rejectsExcessiveDecimalScaleIncludingLexicalThreeDecimals() {
        assertThrows(IllegalArgumentException.class, () ->
                LeaveRequestPayloadValidator.parseAndValidate(
                        "{\"leaveYear\":2026,\"days\":1.000}"));
        assertThrows(IllegalArgumentException.class, () ->
                LeaveRequestPayloadValidator.parseAndValidate(
                        "{\"leaveYear\":2026,\"days\":0.001}"));
    }

    @Test
    void rejectsOutOfRangeDaysAndYears() {
        assertThrows(IllegalArgumentException.class, () ->
                LeaveRequestPayloadValidator.parseAndValidate(
                        "{\"leaveYear\":2026,\"days\":0}"));
        assertThrows(IllegalArgumentException.class, () ->
                LeaveRequestPayloadValidator.parseAndValidate(
                        "{\"leaveYear\":2026,\"days\":365.01}"));
        assertThrows(IllegalArgumentException.class, () ->
                LeaveRequestPayloadValidator.parseAndValidate(
                        "{\"leaveYear\":1999,\"days\":1}"));
    }
}
