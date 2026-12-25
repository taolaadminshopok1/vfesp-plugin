package com.bakicode.antiespfreecam.esp;

import com.bakicode.antiespfreecam.config.CheatConfig;
import com.github.retrooper.packetevents.protocol.component.ComponentTypes;
import com.github.retrooper.packetevents.protocol.entity.data.EntityData;
import com.github.retrooper.packetevents.protocol.entity.data.EntityDataTypes;
import com.github.retrooper.packetevents.protocol.item.ItemStack;
import com.github.retrooper.packetevents.protocol.item.type.ItemType;
import com.github.retrooper.packetevents.protocol.item.type.ItemTypes;
import com.github.retrooper.packetevents.protocol.player.Equipment;
import com.github.retrooper.packetevents.protocol.player.EquipmentSlot;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Opt-in Metadata Anti-ESP spoofer defeating HealthIndicators and ArmorESP mods without breaking
 * death animations, blocking shields, or visible totems of undying.
 *
 * <p>All index checks are strictly type-verified against {@link EntityDataTypes} so protocol
 * differences across Minecraft 1.21.0 - 1.21.11 (including the 1.21.9 Avatar superclass shift)
 * never corrupt skin customization bits or hand-active shield flags.</p>
 */
public final class MetadataSpoofer {

    /** LivingEntity SynchedEntityData indices (1.17 - 1.21.11). */
    public static final int INDEX_LIVING_HEALTH = 9;
    public static final int INDEX_LIVING_POTION_PARTICLES = 10;
    public static final int INDEX_LIVING_POTION_AMBIENT = 11;

    /** Player absorption hearts index: 15 (1.21.0 - 1.21.8) and 17 (1.21.9 - 1.21.11). */
    public static final int INDEX_PLAYER_ABSORPTION_LEGACY = 15;
    public static final int INDEX_PLAYER_ABSORPTION_1219 = 17;

    private MetadataSpoofer() {
        throw new AssertionError("Utility class");
    }

    /**
     * Spoofs sensitive enemy living-entity metadata fields into a new list when modifications are
     * required, or returns {@code null} if nothing changed (zero unnecessary re-encoding).
     */
    public static List<EntityData<?>> spoofMetadata(List<EntityData<?>> input,
                                                    boolean targetIsPlayer,
                                                    boolean targetIsLiving,
                                                    CheatConfig cfg) {
        if (input == null || input.isEmpty() || cfg == null || !cfg.isMetadataSpoofEnabled()) {
            return null;
        }
        if (!targetIsLiving && !targetIsPlayer) {
            return null;
        }
        if (cfg.isMetadataSpoofPlayersOnly() && !targetIsPlayer) {
            return null;
        }

        boolean spoofHealth = cfg.isSpoofHealth();
        boolean spoofPotions = cfg.isSpoofPotionParticles();
        if (!spoofHealth && !spoofPotions) {
            return null;
        }

        float dummyHealth = cfg.getSpoofHealthValue();
        List<EntityData<?>> modified = null;

        for (int i = 0; i < input.size(); i++) {
            EntityData<?> entry = input.get(i);
            if (entry == null) {
                continue;
            }
            EntityData<?> replacement = spoofEntry(entry, targetIsPlayer, spoofHealth, spoofPotions, dummyHealth);
            if (replacement != null) {
                if (modified == null) {
                    modified = new ArrayList<>(input);
                }
                modified.set(i, replacement);
            }
        }
        return modified;
    }

    private static EntityData<?> spoofEntry(EntityData<?> entry,
                                            boolean targetIsPlayer,
                                            boolean spoofHealth,
                                            boolean spoofPotions,
                                            float dummyHealth) {
        int index = entry.getIndex();

        // LivingEntity health (index 9, FLOAT): keep <= 0.0f untouched so death animations play normally.
        if (spoofHealth && index == INDEX_LIVING_HEALTH && entry.getType() == EntityDataTypes.FLOAT) {
            Object raw = entry.getValue();
            if (raw instanceof Float health && health > 0.0F && Float.compare(health, dummyHealth) != 0) {
                return new EntityData<>(index, EntityDataTypes.FLOAT, dummyHealth);
            }
            return null;
        }

        // Player absorption hearts (FLOAT only — never touches BYTE skin parts or INT score).
        if (spoofHealth && targetIsPlayer
                && (index == INDEX_PLAYER_ABSORPTION_LEGACY || index == INDEX_PLAYER_ABSORPTION_1219)
                && entry.getType() == EntityDataTypes.FLOAT) {
            Object raw = entry.getValue();
            if (raw instanceof Float absorption && absorption > 0.0F) {
                return new EntityData<>(index, EntityDataTypes.FLOAT, 0.0F);
            }
            return null;
        }

        // LivingEntity potion particles (index 10: PARTICLES list on 1.20.5-1.21.11, INT color on older clients).
        if (spoofPotions && index == INDEX_LIVING_POTION_PARTICLES) {
            if (entry.getType() == EntityDataTypes.PARTICLES) {
                Object raw = entry.getValue();
                if (raw instanceof List<?> list && !list.isEmpty()) {
                    return new EntityData<>(index, EntityDataTypes.PARTICLES, Collections.emptyList());
                }
            } else if (entry.getType() == EntityDataTypes.INT) {
                Object raw = entry.getValue();
                if (raw instanceof Integer color && color != 0) {
                    return new EntityData<>(index, EntityDataTypes.INT, 0);
                }
            }
            return null;
        }

        // LivingEntity potion ambient flag (index 11, BOOLEAN).
        if (spoofPotions && index == INDEX_LIVING_POTION_AMBIENT && entry.getType() == EntityDataTypes.BOOLEAN) {
            Object raw = entry.getValue();
            if (Boolean.TRUE.equals(raw)) {
                return new EntityData<>(index, EntityDataTypes.BOOLEAN, Boolean.FALSE);
            }
            return null;
        }

        return null;
    }

    /**
     * Spoofs armor durability and/or enchantment glint on enemy {@code ENTITY_EQUIPMENT} packets
     * without altering shields, totems of undying, or held hand items.
     *
     * @return modified equipment list, or {@code null} if no changes were required
     */
    public static List<Equipment> spoofEquipment(List<Equipment> equipmentList,
                                                 boolean targetIsPlayer,
                                                 CheatConfig cfg) {
        if (equipmentList == null || equipmentList.isEmpty() || cfg == null || !cfg.isMetadataSpoofEnabled()) {
            return null;
        }
        if (cfg.isMetadataSpoofPlayersOnly() && !targetIsPlayer) {
            return null;
        }
        boolean spoofGlint = cfg.isSpoofArmorEnchantGlint();
        boolean spoofDurability = cfg.isSpoofArmorDurability();
        if (!spoofGlint && !spoofDurability) {
            return null;
        }

        List<Equipment> modified = null;
        for (int i = 0; i < equipmentList.size(); i++) {
            Equipment eq = equipmentList.get(i);
            if (eq == null || eq.getItem() == null || !isArmorSlot(eq.getSlot())) {
                continue;
            }
            ItemStack item = eq.getItem();
            if (isProtectedHandUtility(item.getType())) {
                continue;
            }
            ItemStack spoofed = spoofArmorItem(item, spoofGlint, spoofDurability);
            if (spoofed != null) {
                if (modified == null) {
                    modified = new ArrayList<>(equipmentList);
                }
                modified.set(i, new Equipment(eq.getSlot(), spoofed));
            }
        }
        return modified;
    }

    private static ItemStack spoofArmorItem(ItemStack original, boolean spoofGlint, boolean spoofDurability) {
        boolean needsDurabilityStrip = spoofDurability && original.getDamageValue() > 0;
        boolean hasEnchants = false;
        boolean hasStored = false;
        boolean hasGlintOverride = false;
        if (spoofGlint) {
            var ench = original.getComponentOr(ComponentTypes.ENCHANTMENTS, null);
            hasEnchants = ench != null && !ench.isEmpty();
            var stored = original.getComponentOr(ComponentTypes.STORED_ENCHANTMENTS, null);
            hasStored = stored != null && !stored.isEmpty();
            hasGlintOverride = Boolean.TRUE.equals(
                    original.getComponentOr(ComponentTypes.ENCHANTMENT_GLINT_OVERRIDE, null));
        }
        boolean needsGlintStrip = hasEnchants || hasStored || hasGlintOverride;

        if (!needsDurabilityStrip && !needsGlintStrip) {
            return null;
        }

        ItemStack copy = original.copy();
        if (needsDurabilityStrip) {
            copy.setComponent(ComponentTypes.DAMAGE, 0);
        }
        if (needsGlintStrip) {
            copy.setComponent(ComponentTypes.ENCHANTMENTS,
                    com.github.retrooper.packetevents.protocol.component.builtin.item.ItemEnchantments.EMPTY);
            if (hasStored) {
                copy.unsetComponent(ComponentTypes.STORED_ENCHANTMENTS);
            }
            copy.setComponent(ComponentTypes.ENCHANTMENT_GLINT_OVERRIDE, Boolean.FALSE);
        }
        return copy;
    }

    public static boolean isArmorSlot(EquipmentSlot slot) {
        return slot == EquipmentSlot.HELMET
                || slot == EquipmentSlot.CHEST_PLATE
                || slot == EquipmentSlot.LEGGINGS
                || slot == EquipmentSlot.BOOTS
                || slot == EquipmentSlot.BODY;
    }

    public static boolean isProtectedHandUtility(ItemType type) {
        return type == null || type == ItemTypes.AIR
                || type == ItemTypes.SHIELD
                || type == ItemTypes.TOTEM_OF_UNDYING;
    }
}
