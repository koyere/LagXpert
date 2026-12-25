package me.koyere.lagxpert.system;

import me.koyere.lagxpert.LagXpert;
import org.bukkit.Chunk;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.AbstractVillager;
import org.bukkit.entity.Ambient;
import org.bukkit.entity.Animals;
import org.bukkit.entity.Boss;
import org.bukkit.entity.Enderman;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Fish;
import org.bukkit.entity.Ghast;
import org.bukkit.entity.Golem;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Mob;
import org.bukkit.entity.Monster;
import org.bukkit.entity.Phantom;
import org.bukkit.entity.Slime;
import org.bukkit.entity.Squid;
import org.bukkit.entity.Tameable;
import org.bukkit.entity.ZombieVillager;
import org.bukkit.inventory.EntityEquipment;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Decides which entities may be deleted. Every system that removes or alters
 * entities asks here, so they all agree on what belongs to a player, a plugin or
 * a map maker.
 *
 * All methods must be called on the thread that owns the entity.
 */
public final class EntityProtection {

    /** What a mob means to the players of the server. */
    public enum Kind {
        /** Comes back by itself: hostile mobs, bats, squid, wild fish. */
        EXPENDABLE,
        /** Farm animals, mounts and anything else a player may have raised. */
        PASSIVE,
        /** Bosses, villagers and golems. Never removed. */
        PRECIOUS
    }

    private static final Entity[] NONE = new Entity[0];

    /** Compared by name because these types do not exist on every supported version. */
    private static final Set<String> BOSS_TYPES = setOf(
            "WITHER", "ENDER_DRAGON", "ELDER_GUARDIAN", "WARDEN");

    /** Metadata used by common NPC and custom mob plugins. */
    private static final String[] PLUGIN_METADATA = {
            "NPC", "mythicmob", "MythicMob", "shopkeeper", "MyPet",
            "plugin-created", "custom-entity", "protected", "boss", "special"};

    private static final Set<String> NATURAL_ARMOR_MATERIALS = setOf(
            "LEATHER", "GOLDEN", "CHAINMAIL", "COPPER", "IRON", "DIAMOND");

    private static final Map<String, Set<String>> NATURAL_WEAPONS = naturalWeapons();

    private static final Method ENTITIES_LOADED = find(Chunk.class, "isEntitiesLoaded");
    private static final Method FROM_BUCKET = findFromBucket();

    private EntityProtection() {
    }

    /**
     * Entities of a chunk, or none while the server is still reading them from
     * disk. Since 1.17 they load after the chunk, and Spigot blocks the main
     * thread when they are requested too early.
     */
    public static Entity[] loadedEntities(Chunk chunk) {
        if (ENTITIES_LOADED != null && Boolean.FALSE.equals(invoke(ENTITIES_LOADED, chunk))) {
            return NONE;
        }
        return chunk.getEntities();
    }

    public static boolean isBoss(Mob mob) {
        return mob instanceof Boss || BOSS_TYPES.contains(mob.getType().name());
    }

    public static Kind kindOf(Mob mob) {
        if (isBoss(mob) || mob instanceof AbstractVillager || mob instanceof Golem) {
            return Kind.PRECIOUS;
        }
        if (mob instanceof Animals) {
            return Kind.PASSIVE;
        }
        if (mob instanceof Monster || mob instanceof Slime || mob instanceof Ghast || mob instanceof Phantom
                || mob instanceof Ambient || mob instanceof Squid) {
            return Kind.EXPENDABLE;
        }
        if (mob instanceof Fish && isKnownWild(mob)) {
            return Kind.EXPENDABLE;
        }
        return Kind.PASSIVE;
    }

    /** Only Paper can tell an aquarium fish from a wild one. When in doubt it is a pet. */
    private static boolean isKnownWild(Mob fish) {
        return FROM_BUCKET != null
                && !"TADPOLE".equals(fish.getType().name())
                && Boolean.FALSE.equals(invoke(FROM_BUCKET, fish));
    }

    public static boolean isNamed(Entity entity) {
        String name = entity.getCustomName();
        return name != null && !name.trim().isEmpty();
    }

    public static boolean isTamed(Entity entity) {
        return entity instanceof Tameable && ((Tameable) entity).isTamed();
    }

    public static boolean isLeashed(Entity entity) {
        return entity instanceof LivingEntity && ((LivingEntity) entity).isLeashed();
    }

    public static boolean isRidingOrRidden(Entity entity) {
        return entity.getVehicle() != null || !entity.getPassengers().isEmpty();
    }

    /**
     * True when the game itself must keep this mob: it will never despawn, picked
     * something up, or is halfway through being cured.
     */
    public static boolean isKeptByGame(Mob mob) {
        if (!mob.getRemoveWhenFarAway()) {
            return true;
        }
        if (mob instanceof Enderman && ((Enderman) mob).getCarriedBlock() != null) {
            return true;
        }
        return mob instanceof ZombieVillager && ((ZombieVillager) mob).isConverting();
    }

    /**
     * True when the entity was clearly set up by a plugin or a map maker: an NPC,
     * an entity that is not saved with the world, a statue without AI, or one that
     * cannot be hurt.
     */
    public static boolean isStaged(Entity entity) {
        if (!entity.isPersistent() || entity.isInvulnerable()) {
            return true;
        }
        if (entity instanceof Mob && !((Mob) entity).hasAI()) {
            return true;
        }
        for (String key : PLUGIN_METADATA) {
            if (entity.hasMetadata(key)) {
                return true;
            }
        }
        return false;
    }

    /** True when another plugin or a data pack stored its own data or tag on the entity. */
    public static boolean hasForeignData(Entity entity) {
        if (!entity.getScoreboardTags().isEmpty()) {
            return true;
        }
        if (entity.getPersistentDataContainer().isEmpty()) {
            return false;
        }
        String own = LagXpert.getInstance().getName().toLowerCase(Locale.ROOT);
        for (NamespacedKey key : entity.getPersistentDataContainer().getKeys()) {
            if (!own.equals(key.getNamespace())) {
                return true;
            }
        }
        return false;
    }

    public static boolean isPluginOwned(Entity entity) {
        return isStaged(entity) || hasForeignData(entity);
    }

    /**
     * True when the mob holds or wears something a player would miss.
     *
     * Skeletons always carry a bow and zombies often spawn in armour, so ordinary
     * spawn gear does not count. Picked up items always drop, which is how they
     * are told apart from spawn gear.
     */
    public static boolean hasValuableGear(Mob mob) {
        EntityEquipment gear = mob.getEquipment();
        if (gear == null) {
            return false;
        }
        String type = mob.getType().name();
        return isValuable(type, gear.getItemInMainHand(), gear.getItemInMainHandDropChance())
                || isValuable(type, gear.getItemInOffHand(), gear.getItemInOffHandDropChance())
                || isValuable(type, gear.getHelmet(), gear.getHelmetDropChance())
                || isValuable(type, gear.getChestplate(), gear.getChestplateDropChance())
                || isValuable(type, gear.getLeggings(), gear.getLeggingsDropChance())
                || isValuable(type, gear.getBoots(), gear.getBootsDropChance());
    }

    private static boolean isValuable(String mobType, ItemStack item, float dropChance) {
        if (item == null || item.getType().isAir()) {
            return false;
        }
        String name = item.getType().name();
        // Raid captains and drowned spawn with these as a guaranteed drop.
        if (name.endsWith("_BANNER") || name.equals("NAUTILUS_SHELL")) {
            return false;
        }
        if (dropChance >= 1.0f || !isSpawnGear(mobType, name)) {
            return true;
        }
        if (!item.hasItemMeta()) {
            return false;
        }
        ItemMeta meta = item.getItemMeta();
        return meta != null && (meta.hasDisplayName() || meta.hasLore()
                || !meta.getPersistentDataContainer().isEmpty());
    }

    private static boolean isSpawnGear(String mobType, String item) {
        // Worn on Halloween.
        if (item.equals("CARVED_PUMPKIN") || item.equals("JACK_O_LANTERN")) {
            return true;
        }
        if (item.endsWith("_HELMET") || item.endsWith("_CHESTPLATE")
                || item.endsWith("_LEGGINGS") || item.endsWith("_BOOTS")) {
            return NATURAL_ARMOR_MATERIALS.contains(item.substring(0, item.lastIndexOf('_')));
        }
        return NATURAL_WEAPONS.getOrDefault(mobType, Collections.emptySet()).contains(item);
    }

    private static Map<String, Set<String>> naturalWeapons() {
        Map<String, Set<String>> weapons = new HashMap<>();
        Set<String> zombie = setOf("IRON_SWORD", "IRON_SHOVEL", "IRON_SPEAR");
        weapons.put("ZOMBIE", zombie);
        weapons.put("HUSK", zombie);
        weapons.put("ZOMBIE_VILLAGER", zombie);
        weapons.put("DROWNED", setOf("TRIDENT", "FISHING_ROD"));
        Set<String> bow = setOf("BOW");
        weapons.put("SKELETON", bow);
        weapons.put("STRAY", bow);
        weapons.put("BOGGED", bow);
        weapons.put("PARCHED", bow);
        weapons.put("ILLUSIONER", bow);
        weapons.put("WITHER_SKELETON", setOf("STONE_SWORD"));
        weapons.put("PIGLIN", setOf("GOLDEN_SWORD", "GOLDEN_SPEAR", "CROSSBOW"));
        weapons.put("PIGLIN_BRUTE", setOf("GOLDEN_AXE"));
        weapons.put("ZOMBIFIED_PIGLIN", setOf("GOLDEN_SWORD", "GOLDEN_SPEAR"));
        weapons.put("PILLAGER", setOf("CROSSBOW"));
        weapons.put("VINDICATOR", setOf("IRON_AXE"));
        weapons.put("VEX", setOf("IRON_SWORD"));
        weapons.put("WITCH", setOf("POTION", "GLASS_BOTTLE"));
        return weapons;
    }

    private static Set<String> setOf(String... values) {
        return new HashSet<>(Arrays.asList(values));
    }

    private static Method find(Class<?> owner, String name) {
        try {
            return owner.getMethod(name);
        } catch (NoSuchMethodException | LinkageError e) {
            return null;
        }
    }

    private static Method findFromBucket() {
        try {
            return find(Class.forName("io.papermc.paper.entity.Bucketable"), "isFromBucket");
        } catch (ClassNotFoundException | LinkageError e) {
            return null;
        }
    }

    private static Object invoke(Method method, Object target) {
        try {
            return method.invoke(target);
        } catch (ReflectiveOperationException | RuntimeException e) {
            return null;
        }
    }
}
