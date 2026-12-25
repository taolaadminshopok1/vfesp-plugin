package com.bakicode.antiespfreecam.esp;

import com.bakicode.antiespfreecam.config.CheatConfig;
import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.PacketEventsAPI;
import com.github.retrooper.packetevents.manager.server.ServerManager;
import com.github.retrooper.packetevents.manager.server.ServerVersion;
import com.github.retrooper.packetevents.protocol.component.ComponentTypes;
import com.github.retrooper.packetevents.protocol.component.builtin.item.ItemEnchantments;
import com.github.retrooper.packetevents.protocol.entity.data.EntityData;
import com.github.retrooper.packetevents.protocol.entity.data.EntityDataTypes;
import com.github.retrooper.packetevents.protocol.item.ItemStack;
import com.github.retrooper.packetevents.protocol.item.enchantment.type.EnchantmentTypes;
import com.github.retrooper.packetevents.protocol.item.type.ItemTypes;
import com.github.retrooper.packetevents.protocol.particle.Particle;
import com.github.retrooper.packetevents.protocol.particle.type.ParticleTypes;
import com.github.retrooper.packetevents.protocol.player.Equipment;
import com.github.retrooper.packetevents.protocol.player.EquipmentSlot;
import com.github.retrooper.packetevents.settings.PacketEventsSettings;
import io.github.retrooper.packetevents.impl.netty.NettyManagerImpl;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

final class MetadataSpooferTest {

    private static PacketEventsAPI<?> previousApi;

    @BeforeAll
    static void installTestPacketEventsStub() {
        previousApi = PacketEvents.getAPI();
        PacketEventsAPI<?> mockApi = Mockito.mock(PacketEventsAPI.class);
        ServerManager serverManager = Mockito.mock(ServerManager.class);
        Mockito.when(serverManager.getVersion()).thenReturn(ServerVersion.V_1_21_11);
        Mockito.when(mockApi.getSettings()).thenReturn(new PacketEventsSettings());
        Mockito.when(mockApi.getServerManager()).thenReturn(serverManager);
        Mockito.when(mockApi.getNettyManager()).thenReturn(new NettyManagerImpl());
        Mockito.when(mockApi.isInitialized()).thenReturn(true);
        PacketEvents.setAPI(mockApi);
    }

    @AfterAll
    static void restorePacketEventsApi() {
        PacketEvents.setAPI(previousApi);
    }

    @Test
    void disabledByDefaultReturnsNull() {
        CheatConfig defaults = CheatConfig.defaults();
        assertFalse(defaults.isMetadataSpoofEnabled());

        List<EntityData<?>> input = List.of(
                new EntityData<>(MetadataSpoofer.INDEX_LIVING_HEALTH, EntityDataTypes.FLOAT, 5.0F)
        );
        assertNull(MetadataSpoofer.spoofMetadata(input, true, true, defaults));
    }

    @Test
    void spoofsEnemyHealthAbsorptionAndPotionsWhilePreservingDeathAndHandFlags() {
        CheatConfig cfg = CheatConfig.builder()
                .metadataSpoofEnabled(true)
                .spoofHealth(true)
                .spoofHealthValue(20.0F)
                .spoofPotionParticles(true)
                .build();

        List<EntityData<?>> input = List.of(
                new EntityData<>(8, EntityDataTypes.BYTE, (byte) 0x01), // Active shield hand state
                new EntityData<>(MetadataSpoofer.INDEX_LIVING_HEALTH, EntityDataTypes.FLOAT, 4.5F),
                new EntityData<>(MetadataSpoofer.INDEX_LIVING_POTION_PARTICLES, EntityDataTypes.PARTICLES,
                        List.of(new Particle<>(ParticleTypes.ENTITY_EFFECT))),
                new EntityData<>(MetadataSpoofer.INDEX_LIVING_POTION_AMBIENT, EntityDataTypes.BOOLEAN, true),
                new EntityData<>(MetadataSpoofer.INDEX_PLAYER_ABSORPTION_1219, EntityDataTypes.FLOAT, 8.0F),
                new EntityData<>(16, EntityDataTypes.BYTE, (byte) 0x7F) // Player skin model parts
        );

        List<EntityData<?>> spoofed = MetadataSpoofer.spoofMetadata(input, true, true, cfg);
        assertNotNull(spoofed);
        assertEquals((byte) 0x01, spoofed.get(0).getValue(), "Hand active/shield flag must never be altered");
        assertEquals(20.0F, (Float) spoofed.get(1).getValue(), 1.0E-5F, "Damaged health must be spoofed to full/dummy");
        assertTrue(((List<?>) spoofed.get(2).getValue()).isEmpty(), "Potion particles list must be cleared");
        assertEquals(Boolean.FALSE, spoofed.get(3).getValue(), "Potion ambient flag must be cleared");
        assertEquals(0.0F, (Float) spoofed.get(4).getValue(), 1.0E-5F, "Absorption hearts must be spoofed to 0");
        assertEquals((byte) 0x7F, spoofed.get(5).getValue(), "Player skin parts byte must remain intact");

        // Dead entity health (<= 0.0f) must NOT be spoofed so death animation plays normally
        List<EntityData<?>> deadMeta = List.of(
                new EntityData<>(MetadataSpoofer.INDEX_LIVING_HEALTH, EntityDataTypes.FLOAT, 0.0F)
        );
        assertNull(MetadataSpoofer.spoofMetadata(deadMeta, true, true, cfg),
                "Dead entity health <= 0.0f must remain untouched");
    }

    @Test
    void spoofsArmorEnchantGlintAndDurabilityWithoutBreakingShieldsOrTotems() {
        CheatConfig cfg = CheatConfig.builder()
                .metadataSpoofEnabled(true)
                .spoofArmorEnchantGlint(true)
                .spoofArmorDurability(true)
                .build();

        ItemStack chestplate = ItemStack.builder()
                .type(ItemTypes.NETHERITE_CHESTPLATE)
                .amount(1)
                .build();
        chestplate.setComponent(ComponentTypes.DAMAGE, 180);
        chestplate.setComponent(ComponentTypes.ENCHANTMENTS,
                new ItemEnchantments(Map.of(EnchantmentTypes.ALL_DAMAGE_PROTECTION, 4)));

        ItemStack shield = ItemStack.builder()
                .type(ItemTypes.SHIELD)
                .amount(1)
                .build();
        shield.setComponent(ComponentTypes.DAMAGE, 50);
        shield.setComponent(ComponentTypes.ENCHANTMENTS,
                new ItemEnchantments(Map.of(EnchantmentTypes.UNBREAKING, 3)));

        ItemStack totem = ItemStack.builder()
                .type(ItemTypes.TOTEM_OF_UNDYING)
                .amount(1)
                .build();

        List<Equipment> original = List.of(
                new Equipment(EquipmentSlot.CHEST_PLATE, chestplate),
                new Equipment(EquipmentSlot.OFF_HAND, shield),
                new Equipment(EquipmentSlot.MAIN_HAND, totem)
        );

        List<Equipment> spoofed = MetadataSpoofer.spoofEquipment(original, true, cfg);
        assertNotNull(spoofed);

        // Armor slot stripped of durability damage and enchantments/glint
        ItemStack spoofedChest = spoofed.get(0).getItem();
        assertEquals(0, spoofedChest.getDamageValue());
        assertEquals(0, spoofedChest.getComponentOr(ComponentTypes.DAMAGE, 0));
        ItemEnchantments spoofedEnch = spoofedChest.getComponentOr(ComponentTypes.ENCHANTMENTS, ItemEnchantments.EMPTY);
        assertTrue(spoofedEnch.isEmpty(), "Armor enchantments must be stripped");
        assertEquals(Boolean.FALSE, spoofedChest.getComponentOr(ComponentTypes.ENCHANTMENT_GLINT_OVERRIDE, null));

        // Original server ItemStack instance was NOT mutated in place
        ItemEnchantments origEnch = chestplate.getComponentOr(ComponentTypes.ENCHANTMENTS, ItemEnchantments.EMPTY);
        assertFalse(origEnch.isEmpty());
        assertEquals(180, chestplate.getComponentOr(ComponentTypes.DAMAGE, 0));

        // Shield and Totem of Undying in hand slots remain 100% untouched
        assertSame(shield, spoofed.get(1).getItem(), "Visible shield must not be altered");
        assertSame(totem, spoofed.get(2).getItem(), "Visible totem must not be altered");
    }
}
