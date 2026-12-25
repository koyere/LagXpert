package me.koyere.lagxpert.system;

import me.koyere.lagxpert.LagXpert;
import org.bukkit.Bukkit;
import org.bukkit.World;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.Map;

/**
 * Temporarily lowers the simulation and view distance of every world while the
 * server is overloaded, and puts the original values back afterwards.
 *
 * The simulation distance decides how many chunks tick around each player, so it
 * is the most effective relief there is, and unlike removing entities it is
 * completely reversible. Distances are only ever lowered, and a value changed by
 * someone else in the meantime is left alone.
 *
 * Needs a server that can change distances at runtime (Paper, Folia and forks
 * since 1.18). Elsewhere it does nothing.
 */
final class DistanceManager {

    /** Lowest distance the server accepts. */
    private static final int MINIMUM = 2;

    private final Setting simulation = new Setting("SimulationDistance");
    private final Setting view = new Setting("ViewDistance");

    boolean isSupported() {
        return simulation.isSupported();
    }

    /** Applies the given caps to every world. A cap of 0 or less means "original value". */
    void apply(int simulationCap, int viewCap) {
        for (World world : Bukkit.getWorlds()) {
            // The simulation distance may never exceed the view distance.
            view.apply(world, viewCap);
            simulation.apply(world, simulationCap);
        }
    }

    /** True while the simulation distance of at least one world is below its normal value. */
    boolean isSimulationLowered() {
        return !simulation.changed.isEmpty();
    }

    void restore() {
        apply(0, 0);
    }

    private static final class Setting {
        private final Method getter;
        private Method setter;

        /** World id to {original value, value set by this class}. */
        private final Map<UUID, int[]> changed = new ConcurrentHashMap<>();

        Setting(String name) {
            Method foundGetter = null;
            Method foundSetter = null;
            try {
                foundGetter = World.class.getMethod("get" + name);
                foundSetter = World.class.getMethod("set" + name, int.class);
            } catch (NoSuchMethodException ignored) {
                // Not available on this server.
            }
            getter = foundGetter;
            setter = foundSetter;
        }

        boolean isSupported() {
            return getter != null && setter != null;
        }

        void apply(World world, int cap) {
            if (!isSupported()) {
                return;
            }
            try {
                int current = (Integer) getter.invoke(world);
                int[] previous = changed.get(world.getUID());
                if (previous != null && previous[1] != current) {
                    // Somebody else took over; their value is the new original.
                    changed.remove(world.getUID());
                    previous = null;
                }
                int original = previous != null ? previous[0] : current;
                int target = cap > 0 ? Math.min(original, Math.max(MINIMUM, cap)) : original;
                if (target != current) {
                    setter.invoke(world, target);
                }
                if (target == original) {
                    changed.remove(world.getUID());
                } else {
                    changed.put(world.getUID(), new int[]{original, target});
                }
            } catch (InvocationTargetException | IllegalAccessException | RuntimeException e) {
                Throwable cause = e.getCause() != null ? e.getCause() : e;
                setter = null;
                LagXpert.getInstance().getLogger().warning(
                        "This server does not allow changing distances at runtime (" + cause
                                + "). Dynamic distances are off.");
            }
        }
    }
}
