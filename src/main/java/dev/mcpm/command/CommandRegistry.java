package dev.mcpm.command;

import java.util.*;

/**
 * Registry for all MCPM subcommands.
 *
 * Separates command registration from command dispatch.
 * External code (e.g., add-on plugins) can register new subcommands
 * by calling {@link #register(McpmCommand)} before the dispatcher is built.
 *
 * Commands are stored in insertion order, which controls /help display order.
 */
public class CommandRegistry {

    /** Ordered list — insertion order = /help display order. */
    private final List<McpmCommand> ordered = new ArrayList<>();

    /** name/alias → command. Case-insensitive. */
    private final Map<String, McpmCommand> index = new HashMap<>();

    /**
     * Register a subcommand. If a command with the same name or alias is already
     * registered, it is replaced (allows overriding built-in commands).
     */
    public void register(McpmCommand cmd) {
        // Remove any existing command with conflicting name or alias
        String lower = cmd.getName().toLowerCase();
        McpmCommand existing = index.get(lower);
        if (existing != null) {
            ordered.remove(existing);
            index.values().removeIf(v -> v == existing);
        }

        ordered.add(cmd);
        index.put(lower, cmd);
        for (String alias : cmd.getAliases()) {
            index.put(alias.toLowerCase(), cmd);
        }
    }

    /**
     * Look up a command by name or alias.
     * Returns null if not found.
     */
    public McpmCommand find(String nameOrAlias) {
        if (nameOrAlias == null) return null;
        return index.get(nameOrAlias.toLowerCase());
    }

    /**
     * Returns all registered commands in display order (no duplicates for aliases).
     */
    public List<McpmCommand> all() {
        return Collections.unmodifiableList(ordered);
    }

    /** Returns all registered names and aliases for tab-completion. */
    public Set<String> allNames() {
        return Collections.unmodifiableSet(index.keySet());
    }
}
