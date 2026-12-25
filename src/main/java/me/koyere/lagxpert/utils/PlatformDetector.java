package me.koyere.lagxpert.utils;

import me.koyere.lagxpert.LagXpert;
import org.bukkit.Bukkit;

/**
 * Detects the server platform (Folia, Paper, Spigot, Bukkit) and Bedrock compatibility plugins.
 * Provides platform-specific optimizations and compatibility layers.
 * 
 * Performance considerations:
 * - Detection runs only once at startup
 * - Results are cached for the entire plugin lifecycle
 * - No reflection during runtime operations
 */
public class PlatformDetector {
    
    private static PlatformType platformType = null;
    private static boolean isGeyserEnabled = false;
    private static boolean isFloodgateEnabled = false;
    private static boolean hasRegionScheduler = false;
    private static boolean hasAsyncScheduler = false;
    private static boolean hasGlobalRegionScheduler = false;
    
    public enum PlatformType {
        FOLIA("Folia", true),
        PAPER("Paper", false), 
        SPIGOT("Spigot", false),
        BUKKIT("Bukkit", false);
        
        private final String displayName;
        private final boolean useRegionScheduler;
        
        PlatformType(String displayName, boolean useRegionScheduler) {
            this.displayName = displayName;
            this.useRegionScheduler = useRegionScheduler;
        }
        
        public String getDisplayName() { return displayName; }
        public boolean shouldUseRegionScheduler() { return useRegionScheduler; }
    }
    
    /**
     * Performs platform detection. Called only once during plugin initialization.
     * Uses lazy loading pattern for optimal performance.
     */
    public static void detectPlatform() {
        if (platformType != null) {
            return; // Already detected
        }
        
        try {
            // Check for Folia first (most specific)
            if (checkFoliaSupport()) {
                platformType = PlatformType.FOLIA;
            }
            // Check for Paper
            else if (checkPaperSupport()) {
                platformType = PlatformType.PAPER;
            }
            // Check for Spigot
            else if (checkSpigotSupport()) {
                platformType = PlatformType.SPIGOT;
            }
            // Fallback to Bukkit
            else {
                platformType = PlatformType.BUKKIT;
            }
            
            // Detect Bedrock compatibility plugins
            detectBedrockPlugins();
            
        } catch (Exception e) {
            // Fallback to safest option
            platformType = PlatformType.BUKKIT;
            LagXpert.getInstance().getLogger().warning("Platform detection failed, falling back to Bukkit: " + e.getMessage());
        }
    }
    
    /**
     * Detects regionised threading rather than the "Folia" brand name, so forks
     * such as Canvas, Luminol or Kaiiju are recognised under their own names.
     *
     * Paper ships the same scheduler interfaces but backs them with "Fallback"
     * implementations that run on the main thread, which is what tells them apart.
     */
    private static boolean checkFoliaSupport() {
        String pkg = "io.papermc.paper.threadedregions.";
        hasRegionScheduler = classExists(pkg + "scheduler.RegionScheduler");
        hasAsyncScheduler = classExists(pkg + "scheduler.AsyncScheduler");
        hasGlobalRegionScheduler = classExists(pkg + "scheduler.GlobalRegionScheduler");

        if (classExists(pkg + "RegionizedServer")) {
            return true;
        }
        if (!hasRegionScheduler) {
            return false;
        }
        try {
            Object scheduler = Bukkit.class.getMethod("getRegionScheduler").invoke(null);
            return scheduler != null && !scheduler.getClass().getSimpleName().contains("Fallback");
        } catch (ReflectiveOperationException e) {
            return false;
        }
    }

    private static boolean classExists(String name) {
        try {
            Class.forName(name);
            return true;
        } catch (ClassNotFoundException | LinkageError e) {
            return false;
        }
    }

    /**
     * Checks if the server is running Paper.
     */
    private static boolean checkPaperSupport() {
        try {
            Class.forName("com.destroystokyo.paper.PaperConfig");
            return true;
        } catch (ClassNotFoundException e) {
            try {
                // Check newer Paper versions
                Class.forName("io.papermc.paper.configuration.Configuration");
                return true;
            } catch (ClassNotFoundException ex) {
                return false;
            }
        }
    }
    
    /**
     * Checks if the server is running Spigot.
     */
    private static boolean checkSpigotSupport() {
        try {
            Class.forName("org.spigotmc.SpigotConfig");
            return true;
        } catch (ClassNotFoundException e) {
            return false;
        }
    }
    
    /**
     * Detects Bedrock compatibility plugins (Geyser and Floodgate).
     * Performance-optimized to avoid repeated checks.
     */
    private static void detectBedrockPlugins() {
        // Check for Geyser
        isGeyserEnabled = Bukkit.getPluginManager().getPlugin("Geyser-Spigot") != null ||
                         Bukkit.getPluginManager().getPlugin("Geyser-Standalone") != null;
        
        // Check for Floodgate
        isFloodgateEnabled = Bukkit.getPluginManager().getPlugin("floodgate") != null;
    }
    
    // Public getters for platform information
    public static PlatformType getPlatformType() {
        if (platformType == null) {
            detectPlatform();
        }
        return platformType;
    }
    
    public static boolean isFolia() {
        return getPlatformType() == PlatformType.FOLIA;
    }
    
    public static boolean isPaper() {
        return getPlatformType() == PlatformType.PAPER;
    }
    
    public static boolean isSpigot() {
        return getPlatformType() == PlatformType.SPIGOT;
    }
    
    public static boolean isBukkit() {
        return getPlatformType() == PlatformType.BUKKIT;
    }
    
    public static boolean isGeyserEnabled() {
        return isGeyserEnabled;
    }
    
    public static boolean isFloodgateEnabled() {
        return isFloodgateEnabled;
    }
    
    public static boolean hasBedrockSupport() {
        return isGeyserEnabled || isFloodgateEnabled;
    }
    
    public static boolean hasRegionScheduler() {
        return hasRegionScheduler;
    }
    
    public static boolean hasAsyncScheduler() {
        return hasAsyncScheduler;
    }
    
    public static boolean hasGlobalRegionScheduler() {
        return hasGlobalRegionScheduler;
    }
    
    /**
     * Returns a summary of detected platform features.
     */
    public static String getPlatformSummary() {
        StringBuilder summary = new StringBuilder(Bukkit.getName());
        String version = Bukkit.getBukkitVersion();
        int dash = version.indexOf('-');
        summary.append(' ').append(dash > 0 ? version.substring(0, dash) : version);
        if (isFolia()) {
            summary.append(" (regionised threading)");
        }
        if (hasBedrockSupport()) {
            summary.append(" + Bedrock via ");
            summary.append(isGeyserEnabled && isFloodgateEnabled ? "Geyser/Floodgate"
                    : isGeyserEnabled ? "Geyser" : "Floodgate");
        }
        return summary.toString();
    }
}
