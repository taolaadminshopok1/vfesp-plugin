package com.bakicode.antiespfreecam.esp;

import com.github.retrooper.packetevents.protocol.entity.data.EntityData;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Lightweight, thread-safe per-entity metadata and spawn-data cache populated from outbound
 * server packets so packet-level re-spawns always have accurate protocol metadata even if
 * platform metadata extraction returns partial data.
 */
public final class EntityMetadataCache {

    private final ConcurrentHashMap<Integer, ConcurrentHashMap<Integer, EntityData<?>>> metadataByEntity =
            new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Integer, Integer> spawnDataByEntity = new ConcurrentHashMap<>();

    public void recordSpawnData(int entityId, int data) {
        if (data != 0) {
            spawnDataByEntity.put(entityId, data);
        }
    }

    public int getSpawnData(int entityId, int fallback) {
        Integer cached = spawnDataByEntity.get(entityId);
        return cached != null ? cached : fallback;
    }

    public void mergeMetadata(int entityId, List<EntityData<?>> entries) {
        if (entries == null || entries.isEmpty()) {
            return;
        }
        ConcurrentHashMap<Integer, EntityData<?>> map =
                metadataByEntity.computeIfAbsent(entityId, ignored -> new ConcurrentHashMap<>());
        for (EntityData<?> entry : entries) {
            if (entry != null) {
                map.put(entry.getIndex(), entry);
            }
        }
    }

    public List<EntityData<?>> snapshotMetadata(int entityId) {
        ConcurrentHashMap<Integer, EntityData<?>> map = metadataByEntity.get(entityId);
        if (map == null || map.isEmpty()) {
            return List.of();
        }
        return new ArrayList<>(map.values());
    }

    public void remove(int entityId) {
        metadataByEntity.remove(entityId);
        spawnDataByEntity.remove(entityId);
    }

    public void clear() {
        metadataByEntity.clear();
        spawnDataByEntity.clear();
    }
}
