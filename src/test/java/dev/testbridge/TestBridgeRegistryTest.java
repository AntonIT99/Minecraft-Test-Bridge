package dev.testbridge;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.Map;

import dev.testbridge.api.ActionRequest;
import dev.testbridge.api.TestBridge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TestBridgeRegistryTest
{
    @AfterEach
    void clear()
    {
        TestBridge.stateSourceNames().forEach(TestBridge::removeStateSource);
        TestBridge.actionNames().forEach(TestBridge::removeAction);
    }

    @Test
    void registersAndRemovesStateSources()
    {
        TestBridge.registerStateSource("example", state -> state.put("a", 1L));
        assertTrue(TestBridge.stateSourceNames().contains("example"));
        assertTrue(TestBridge.removeStateSource("example"));
        assertFalse(TestBridge.removeStateSource("example"));
    }

    @Test
    void refusesADuplicateName()
    {
        TestBridge.registerStateSource("example", state ->
        {
        });
        assertThrows(IllegalArgumentException.class, () -> TestBridge.registerStateSource("Example", state ->
        {
        }));
    }

    @Test
    void refusesNamesThatWouldNotSurviveAUrl()
    {
        assertThrows(IllegalArgumentException.class, () -> TestBridge.registerStateSource("has space", state ->
        {
        }));
        assertThrows(IllegalArgumentException.class, () -> TestBridge.registerStateSource("", state ->
        {
        }));
    }

    @Test
    void readsActionParameters()
    {
        ActionRequest request = new ActionRequest(Map.of("count", "3", "on", "yes"), "body");
        assertEquals(3, request.integer("count", 0));
        assertEquals(7, request.integer("missing", 7));
        assertTrue(request.flag("on", false));
        assertEquals("body", request.body());
        assertThrows(IllegalArgumentException.class, () -> request.require("missing"));
    }

    @Test
    void rejectsAParameterThatIsNotANumber()
    {
        ActionRequest request = new ActionRequest(Map.of("count", "lots"), "");
        assertThrows(IllegalArgumentException.class, () -> request.integer("count", 0));
    }
}
