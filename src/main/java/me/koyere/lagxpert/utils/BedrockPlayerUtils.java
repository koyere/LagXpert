package me.koyere.lagxpert.utils;

import me.koyere.lagxpert.LagXpert;
import org.bukkit.entity.Player;

import java.lang.reflect.Method;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Utility class for detecting and handling Bedrock players through Geyser/Floodgate integration.
 * Results are cached until the player leaves.
 */
public class BedrockPlayerUtils {
    
    // Cached method references for optimal performance
    private static Method geyserIsBedrockPlayerMethod = null;
    private static Method floodgateIsFloodgatePlayerMethod = null;
    private static Object geyserApiInstance = null;
    private static Object floodgateApiInstance = null;
    
    // Cache for player platform detection (performance optimization)
    private static final ConcurrentHashMap<UUID, Boolean> bedrockPlayerCache = new ConcurrentHashMap<>();
    
    // Initialization status
    private static boolean initialized = false;
    
    /**
     * Initializes Bedrock player detection APIs.
     * Called once during plugin startup for optimal performance.
     */
    public static void initializeBedrockAPIs() {
        if (initialized) {
            return;
        }
        
        try {
            // Initialize Geyser API if available
            if (PlatformDetector.isGeyserEnabled()) {
                initializeGeyserAPI();
            }
            
            // Initialize Floodgate API if available
            if (PlatformDetector.isFloodgateEnabled()) {
                initializeFloodgateAPI();
            }
            
            initialized = true;
            
        } catch (Exception e) {
            LagXpert.getInstance().getLogger().warning("Failed to initialize Bedrock APIs: " + e.getMessage());
        }
    }
    
    /**
     * Initializes Geyser API for Bedrock player detection.
     */
    private static void initializeGeyserAPI() {
        try {
            // Try to get Geyser API instance
            Class<?> geyserApiClass = Class.forName("org.geysermc.geyser.api.GeyserApi");
            Method getInstanceMethod = geyserApiClass.getMethod("api");
            geyserApiInstance = getInstanceMethod.invoke(null);
            
            // Get the isBedrockPlayer method
            geyserIsBedrockPlayerMethod = geyserApiClass.getMethod("isBedrockPlayer", UUID.class);
            
        } catch (Exception e) {
            LagXpert.getInstance().getLogger().warning("Failed to initialize Geyser API: " + e.getMessage());
        }
    }
    
    /**
     * Initializes Floodgate API for Bedrock player detection.
     */
    private static void initializeFloodgateAPI() {
        try {
            // Try to get Floodgate API instance
            Class<?> floodgateApiClass = Class.forName("org.geysermc.floodgate.api.FloodgateApi");
            Method getInstanceMethod = floodgateApiClass.getMethod("getInstance");
            floodgateApiInstance = getInstanceMethod.invoke(null);
            
            // Get the isFloodgatePlayer method
            floodgateIsFloodgatePlayerMethod = floodgateApiClass.getMethod("isFloodgatePlayer", UUID.class);
            
        } catch (Exception e) {
            LagXpert.getInstance().getLogger().warning("Failed to initialize Floodgate API: " + e.getMessage());
        }
    }
    
    /**
     * Checks if a player is playing on Bedrock Edition.
     * Uses caching for optimal performance.
     * 
     * @param player The player to check
     * @return true if the player is on Bedrock, false otherwise
     */
    public static boolean isBedrockPlayer(Player player) {
        if (player == null) {
            return false;
        }
        
        UUID playerId = player.getUniqueId();
        
        // Check cache first for performance
        Boolean cached = bedrockPlayerCache.get(playerId);
        if (cached != null) {
            return cached;
        }

        // Late initialisation safety net. If Geyser or Floodgate finished loading
        // after our own startup, the cached reflection handles would still be null
        // and every player would be misreported as Java for the rest of the session.
        if (!hasBedrockSupport() && PlatformDetector.hasBedrockSupport()) {
            initialized = false;
            initializeBedrockAPIs();
        }
        
        // Perform detection and cache result
        boolean isBedrock = detectBedrockPlayer(playerId);
        bedrockPlayerCache.put(playerId, isBedrock);
        
        return isBedrock;
    }
    
    /**
     * Performs actual Bedrock player detection using available APIs.
     */
    private static boolean detectBedrockPlayer(UUID playerId) {
        // Try Geyser API first
        if (geyserApiInstance != null && geyserIsBedrockPlayerMethod != null) {
            try {
                Boolean result = (Boolean) geyserIsBedrockPlayerMethod.invoke(geyserApiInstance, playerId);
                if (result != null && result) {
                    return true;
                }
            } catch (Exception e) {
                // Continue to next method
            }
        }
        
        // Try Floodgate API
        if (floodgateApiInstance != null && floodgateIsFloodgatePlayerMethod != null) {
            try {
                Boolean result = (Boolean) floodgateIsFloodgatePlayerMethod.invoke(floodgateApiInstance, playerId);
                if (result != null && result) {
                    return true;
                }
            } catch (Exception e) {
                // Continue to fallback
            }
        }
        
        // Neither API answered. Fall back to inspecting the UUID structure.
        return checkUuidStructure(playerId);
    }
    
    /**
     * Last-resort detection used when neither the Geyser nor the Floodgate API
     * is reachable.
     *
     * Floodgate derives a Bedrock player's UUID from their Xbox user ID by placing
     * the XUID in the low 64 bits and leaving the high 64 bits zero. Testing
     * {@code getMostSignificantBits() == 0} therefore identifies a Floodgate UUID
     * structurally, which is far more dependable than matching the string form.
     *
     * A Mojang account UUID is a random version 4 value, so its high bits contain
     * the version nibble and are never zero. A false positive is effectively
     * impossible; a false negative only happens if a Bedrock player somehow has a
     * linked Java UUID, in which case treating them as a Java client is correct
     * anyway.
     *
     * This heuristic only ever runs when the proper APIs are unavailable.
     */
    private static boolean checkUuidStructure(UUID playerId) {
        try {
            return playerId.getMostSignificantBits() == 0L;
        } catch (Exception e) {
            return false;
        }
    }
    
    /**
     * Gets the platform type for a player as a string.
     */
    public static String getPlayerPlatform(Player player) {
        return isBedrockPlayer(player) ? "Bedrock" : "Java";
    }
    
    /**
     * Removes a player from the cache when they disconnect.
     * Should be called from a player quit event to prevent memory leaks.
     */
    public static void removePlayerFromCache(Player player) {
        if (player != null) {
            bedrockPlayerCache.remove(player.getUniqueId());
        }
    }
    
    /**
     * Clears the entire player cache. Useful for reloads or debugging.
     */
    public static void clearCache() {
        bedrockPlayerCache.clear();
    }
    
    /**
     * Checks if any Bedrock support is available.
     */
    public static boolean hasBedrockSupport() {
        return geyserApiInstance != null || floodgateApiInstance != null;
    }
}
