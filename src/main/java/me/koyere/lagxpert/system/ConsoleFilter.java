package me.koyere.lagxpert.system;

import me.koyere.lagxpert.LagXpert;
import me.koyere.lagxpert.config.YamlFiles;
import me.koyere.lagxpert.utils.MessageManager;
import me.koyere.lagxpert.utils.SchedulerWrapper;
import org.bukkit.Bukkit;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Player;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * Hides repetitive lines from the console window.
 *
 * The server logs through Log4j, so a filter on the Java logger never sees its
 * messages. This filter sits on the console outputs of Log4j only: every line is
 * still written to logs/latest.log. Errors and stack traces are never hidden.
 *
 * Log4j is not part of the plugin API, so it is reached by reflection. When that
 * fails the console simply stays unfiltered.
 */
public class ConsoleFilter {

    /** Longer lines are only searched up to here, which bounds the cost of a bad pattern. */
    private static final int MAX_SEARCHED_LENGTH = 1024;

    private static final int MAX_WAITING_FORWARDS = 20;
    private static final long FORWARD_DELAY_TICKS = 20L;

    private volatile Pattern[] patterns = new Pattern[0];
    private volatile boolean forwardToAdmins;
    private volatile String forwardPermission = "lagxpert.console.view-filtered";

    private final Queue<String> forwards = new ConcurrentLinkedQueue<>();
    private final AtomicInteger waitingForwards = new AtomicInteger();
    private final AtomicBoolean forwardScheduled = new AtomicBoolean();

    private Log4jHook hook;

    public ConsoleFilter() {
        reloadConfig();
    }

    public synchronized void reloadConfig() {
        FileConfiguration config = YamlFiles.load("console-filter.yml");

        forwardToAdmins = config.getBoolean("forward-to-admins", false);
        forwardPermission = config.getString("forward-permission", "lagxpert.console.view-filtered");
        patterns = compile(config.getStringList("filters"));

        boolean wanted = config.getBoolean("enabled", false) && patterns.length > 0;
        if (!wanted) {
            shutdown();
        } else if (hook == null) {
            attach();
        }
    }

    private static Pattern[] compile(List<String> expressions) {
        List<Pattern> compiled = new ArrayList<>();
        for (String expression : expressions) {
            try {
                // A line is hidden when it contains the pattern, so ".*" at the ends adds only cost.
                String core = expression;
                while (core.startsWith(".*") && !core.startsWith(".*?") && !core.startsWith(".*+")) {
                    core = core.substring(2);
                }
                while (core.endsWith(".*") && !core.endsWith("\\.*")) {
                    core = core.substring(0, core.length() - 2);
                }
                if (core.isEmpty()) {
                    LagXpert.getInstance().getLogger().warning(
                            "console-filter.yml: the filter '" + expression + "' would hide everything and is ignored.");
                    continue;
                }
                compiled.add(Pattern.compile(core));
            } catch (PatternSyntaxException e) {
                LagXpert.getInstance().getLogger().warning(
                        "console-filter.yml: '" + expression + "' is not a valid pattern: " + e.getDescription());
            }
        }
        return compiled.toArray(new Pattern[0]);
    }

    private void attach() {
        try {
            Log4jHook created = new Log4jHook(this::shouldHide);
            int outputs = created.attach();
            if (outputs == 0) {
                LagXpert.getInstance().getLogger().warning(
                        "The console filter found no console output it can filter, so nothing will be hidden.");
                return;
            }
            hook = created;
            LagXpert.getInstance().getLogger().info("Console filter active with " + patterns.length
                    + " pattern(s). Hidden lines are still written to logs/latest.log.");
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            LagXpert.getInstance().getLogger().warning(
                    "The console filter does not work on this server and stays off: " + e);
        }
    }

    /** Removes the filter from the console. Called on reload and when the plugin is disabled. */
    public synchronized void shutdown() {
        if (hook != null) {
            hook.detach();
            hook = null;
        }
    }

    /** Called by the logging thread for every console line below the error level. */
    private boolean shouldHide(String message) {
        String searched = message.length() > MAX_SEARCHED_LENGTH
                ? message.substring(0, MAX_SEARCHED_LENGTH) : message;
        for (Pattern pattern : patterns) {
            if (pattern.matcher(searched).find()) {
                if (forwardToAdmins) {
                    queueForward(searched);
                }
                return true;
            }
        }
        return false;
    }

    // ─── Forwarding ─────────────────────────────────────────────────────

    /** Only queues here: the caller may be any thread and must not be held up. */
    private void queueForward(String message) {
        if (waitingForwards.incrementAndGet() <= MAX_WAITING_FORWARDS) {
            forwards.add(message);
        }
        if (forwardScheduled.compareAndSet(false, true)) {
            SchedulerWrapper.runTaskLater(this::flushForwards, FORWARD_DELAY_TICKS);
        }
    }

    private void flushForwards() {
        forwardScheduled.set(false);
        int total = waitingForwards.getAndSet(0);
        List<String> lines = new ArrayList<>();
        for (String line = forwards.poll(); line != null; line = forwards.poll()) {
            lines.add(MessageManager.color("&8[Console] &7") + line);
        }
        if (total > lines.size()) {
            lines.add(MessageManager.color("&8[Console] &7... and " + (total - lines.size()) + " more"));
        }
        for (Player player : Bukkit.getOnlinePlayers()) {
            if (player.hasPermission(forwardPermission)) {
                lines.forEach(player::sendMessage);
            }
        }
    }

    // ─── Log4j ──────────────────────────────────────────────────────────

    /** Installs one Log4j filter on every console appender. */
    static final class Log4jHook implements InvocationHandler {
        private static final String CORE = "org.apache.logging.log4j.core.";

        private final Predicate<String> hide;
        private final Object filter;
        private final Object neutral;
        private final Object deny;
        private final Object started;
        private final Method eventMessage;
        private final Method eventThrown;
        private final Method eventLevel;
        private final Method messageText;
        private final Method levelValue;
        private final int errorLevel;
        private final Class<?> filterable;
        private final Method addFilter;
        private final Method removeFilter;
        private final List<Object> attachedTo = new ArrayList<>();

        Log4jHook(Predicate<String> hide) throws ReflectiveOperationException {
            this.hide = hide;
            Class<?> filterType = Class.forName(CORE + "Filter");
            Class<?> event = Class.forName(CORE + "LogEvent");
            Class<?> level = Class.forName("org.apache.logging.log4j.Level");
            filterable = Class.forName(CORE + "filter.Filterable");

            neutral = constant(CORE + "Filter$Result", "NEUTRAL");
            deny = constant(CORE + "Filter$Result", "DENY");
            started = constant(CORE + "LifeCycle$State", "STARTED");
            eventMessage = event.getMethod("getMessage");
            eventThrown = event.getMethod("getThrown");
            eventLevel = event.getMethod("getLevel");
            messageText = Class.forName("org.apache.logging.log4j.message.Message").getMethod("getFormattedMessage");
            levelValue = level.getMethod("intLevel");
            errorLevel = (Integer) levelValue.invoke(level.getField("ERROR").get(null));
            addFilter = filterable.getMethod("addFilter", filterType);
            removeFilter = filterable.getMethod("removeFilter", filterType);
            filter = Proxy.newProxyInstance(filterType.getClassLoader(), new Class<?>[]{filterType}, this);
        }

        private static Object constant(String type, String name) throws ReflectiveOperationException {
            return Class.forName(type).getField(name).get(null);
        }

        /** @return how many console outputs are filtered now */
        int attach() throws ReflectiveOperationException {
            Object rootLogger = Class.forName("org.apache.logging.log4j.LogManager")
                    .getMethod("getRootLogger").invoke(null);
            Object context = Class.forName(CORE + "Logger").getMethod("getContext").invoke(rootLogger);
            Object configuration = Class.forName(CORE + "LoggerContext").getMethod("getConfiguration").invoke(context);
            Map<?, ?> appenders = (Map<?, ?>) Class.forName(CORE + "config.Configuration")
                    .getMethod("getAppenders").invoke(configuration);
            for (Map.Entry<?, ?> entry : appenders.entrySet()) {
                Object appender = entry.getValue();
                if (filterable.isInstance(appender)
                        && isConsole(String.valueOf(entry.getKey()), appender.getClass().getSimpleName())) {
                    addFilter.invoke(appender, filter);
                    attachedTo.add(appender);
                }
            }
            return attachedTo.size();
        }

        void detach() {
            for (Object appender : attachedTo) {
                try {
                    removeFilter.invoke(appender, filter);
                } catch (ReflectiveOperationException | RuntimeException e) {
                    LagXpert.getInstance().getLogger().warning("Could not remove the console filter: " + e);
                }
            }
            attachedTo.clear();
        }

        /** Terminal, standard output and server window; never the log files. */
        private static boolean isConsole(String name, String type) {
            return !type.contains("File")
                    && (type.contains("Console") || name.contains("Console") || name.equals("SysOut"));
        }

        /** The calls Log4j makes on the filter. Must never throw into the logging system. */
        @Override
        public Object invoke(Object proxy, Method method, Object[] args) {
            switch (method.getName()) {
                case "filter":
                    // Only the variant with a complete event carries everything needed to decide.
                    return args.length == 1 && isHidden(args[0]) ? deny : neutral;
                case "getOnMatch":
                case "getOnMismatch":
                    return neutral;
                case "getState":
                    return started;
                case "isStarted":
                    return true;
                case "isStopped":
                    return false;
                case "equals":
                    return proxy == args[0];
                case "hashCode":
                    return System.identityHashCode(proxy);
                case "toString":
                    return "LagXpert console filter";
                default:
                    return method.getReturnType() == boolean.class ? Boolean.TRUE : null;
            }
        }

        private boolean isHidden(Object event) {
            try {
                // Lower numbers are more severe.
                if ((Integer) levelValue.invoke(eventLevel.invoke(event)) <= errorLevel
                        || eventThrown.invoke(event) != null) {
                    return false;
                }
                Object message = eventMessage.invoke(event);
                String text = message == null ? null : (String) messageText.invoke(message);
                return text != null && hide.test(text);
            } catch (ReflectiveOperationException | RuntimeException e) {
                return false;
            }
        }
    }
}
