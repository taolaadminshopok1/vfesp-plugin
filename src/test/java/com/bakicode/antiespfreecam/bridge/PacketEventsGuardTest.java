package com.bakicode.antiespfreecam.bridge;

import com.github.retrooper.packetevents.PacketEventsAPI;
import com.github.retrooper.packetevents.event.EventManager;
import com.github.retrooper.packetevents.event.PacketListener;
import com.github.retrooper.packetevents.event.PacketListenerCommon;
import com.github.retrooper.packetevents.event.PacketListenerPriority;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

final class PacketEventsGuardTest {

    @Test
    void guardsNullAndUninitializedApiWithoutCallingLifecycleMethods() {
        PacketEventsGuard nullGuard = new PacketEventsGuard(() -> null);
        assertFalse(nullGuard.isReady());
        assertFalse(nullGuard.registerListener(new PacketListener() { }, PacketListenerPriority.LOW));
        assertEquals(0, nullGuard.unregisterAll());

        PacketEventsAPI<?> uninitializedApi = Mockito.mock(PacketEventsAPI.class);
        when(uninitializedApi.isInitialized()).thenReturn(false);

        PacketEventsGuard uninitGuard = new PacketEventsGuard(() -> uninitializedApi);
        assertFalse(uninitGuard.isReady());
        assertFalse(uninitGuard.registerListener(new PacketListener() { }, PacketListenerPriority.LOW));
        assertEquals(0, uninitGuard.getRegisteredListenerCount());

        verify(uninitializedApi, never()).load();
        verify(uninitializedApi, never()).init();
        verify(uninitializedApi, never()).terminate();
    }

    @Test
    void registersAndUnregistersListenersCleanlyWithoutTerminatingExternalApi() {
        PacketEventsAPI<?> api = Mockito.mock(PacketEventsAPI.class);
        EventManager eventManager = Mockito.mock(EventManager.class);
        PacketListenerCommon handle1 = Mockito.mock(PacketListenerCommon.class);
        PacketListenerCommon handle2 = Mockito.mock(PacketListenerCommon.class);

        when(api.isInitialized()).thenReturn(true);
        when(api.getEventManager()).thenReturn(eventManager);
        when(eventManager.registerListener(any(PacketListener.class), any(PacketListenerPriority.class)))
                .thenReturn(handle1, handle2);

        PacketEventsGuard guard = new PacketEventsGuard(() -> api);
        assertTrue(guard.isReady());
        assertTrue(guard.registerListener(new PacketListener() { }, PacketListenerPriority.LOW));
        assertTrue(guard.registerListener(new PacketListener() { }, PacketListenerPriority.LOW));
        assertEquals(2, guard.getRegisteredListenerCount());

        int unregistered = guard.unregisterAll();
        assertEquals(2, unregistered);
        assertEquals(0, guard.getRegisteredListenerCount());

        verify(eventManager).unregisterListener(handle1);
        verify(eventManager).unregisterListener(handle2);
        verify(api, never()).load();
        verify(api, never()).init();
        verify(api, never()).terminate();
    }

    @Test
    void mainSourcesNeverCallForbiddenPacketEventsLifecycleOrProtocolLib() throws IOException {
        Path mainSrc = Path.of("src/main/java");
        assertTrue(Files.isDirectory(mainSrc));

        try (Stream<Path> files = Files.walk(mainSrc)) {
            for (Path path : files.filter(p -> p.toString().endsWith(".java")).toList()) {
                String raw = Files.readString(path);
                assertFalse(raw.contains("com.comphenix.protocol"),
                        "Found ProtocolLib reference in " + path);
                // Strip block and line comments before checking executable calls.
                String codeOnly = raw
                        .replaceAll("(?s)/\\*.*?\\*/", "")
                        .replaceAll("//.*", "");
                assertFalse(codeOnly.contains("PacketEvents.setAPI("),
                        "Forbidden PacketEvents.setAPI() call in " + path);
                assertFalse(codeOnly.contains("PacketEvents.getAPI().load("),
                        "Forbidden PacketEvents.load() call in " + path);
                assertFalse(codeOnly.contains("PacketEvents.getAPI().init("),
                        "Forbidden PacketEvents.init() call in " + path);
                assertFalse(codeOnly.contains("PacketEvents.getAPI().terminate("),
                        "Forbidden PacketEvents.terminate() call in " + path);
            }
        }
    }
}
