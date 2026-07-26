package dev.mcpm.command;

import dev.mcpm.McpmPlugin;
import dev.mcpm.i18n.Messages;
import org.bukkit.command.CommandSender;

import java.util.List;

/**
 * Base interface for all MCPM subcommands.
 * Each subcommand is a self-contained class implementing this interface.
 */
public abstract class McpmCommand {

    protected final McpmPlugin plugin;

    /** Standard color prefix from the i18n bundle. Resolved on every call
     *  so it picks up post- {@code Messages.init} / {@code Messages.reload}
     *  changes without needing a JVM restart. */
    protected static String PREFIX() { return Messages.t("prefix"); }
    /** Section divider from the i18n bundle. Lazy, same reason as PREFIX. */
    protected static String DIV()    { return Messages.t("divider"); }

    protected McpmCommand(McpmPlugin plugin) {
        this.plugin = plugin;
    }

    /** The primary name of this subcommand (lowercase). */
    public abstract String getName();

    /** Optional aliases (lowercase). */
    public List<String> getAliases() { return List.of(); }

    /** Short description shown in /mcpm help. */
    public abstract String getDescription();

    /** Usage line shown in /mcpm help and on wrong args. */
    public abstract String getUsage();

    /** Permission required. Defaults to mcpm.use. */
    public String getPermission() { return "mcpm.use"; }

    /**
     * Execute the command.
     *
     * @param sender The sender (player or console)
     * @param args   Arguments after the subcommand name (args[0] is stripped by dispatcher)
     */
    public abstract void execute(CommandSender sender, String[] args);

    /**
     * Tab-complete suggestions. Return empty list to delegate to default.
     *
     * @param args Partial arguments (args[0] is already the subcommand name, stripped)
     */
    public List<String> tabComplete(CommandSender sender, String[] args) {
        return List.of();
    }

    // ── Convenience helpers ───────────────────────────────────────────────────

    protected void msg(CommandSender sender, String text) {
        sender.sendMessage(text);
    }

    protected void prefixed(CommandSender sender, String text) {
        sender.sendMessage(PREFIX() + text);
    }

    protected void div(CommandSender sender) {
        sender.sendMessage(DIV());
    }

    protected boolean hasArg(String[] args, int index) {
        return args.length > index;
    }

    /** Parse --flag value or -f value from args array. */
    protected String flag(String[] args, String... names) {
        for (int i = 0; i < args.length - 1; i++) {
            for (String name : names) {
                if (args[i].equalsIgnoreCase(name)) return args[i + 1];
            }
        }
        return null;
    }

    /**
     * Returns true if any of the named flags is present in args.
     * Unlike {@link #flag}, this is for boolean flags (no value).
     */
    protected boolean hasFlag(String[] args, String... names) {
        for (String a : args) {
            for (String name : names) {
                if (a.equalsIgnoreCase(name)) return true;
            }
        }
        return false;
    }

    /** Filter tab completion options by the current partial input. */
    protected List<String> filter(List<String> options, String partial) {
        String lp = partial.toLowerCase();
        return options.stream().filter(o -> o.toLowerCase().startsWith(lp)).toList();
    }

    // ── i18n helpers ─────────────────────────────────────────────────────────
    //
    // Three flavours of message send:
    //   t(key, args...)   → translated string (no prefix, no send)
    //   tp(sender, key)   → translated + send with prefix
    //   td(sender, key)   → translated + send as a divider line
    //
    // Resolution order: sender's client locale → plugin default → English.
    // ─────────────────────────────────────────────────────────────────────────

    /** Translate {@code key} using sender's locale (or plugin default). */
    protected String t(CommandSender sender, String key, Object... args) {
        return Messages.t(sender, key, args);
    }

    /** Translate {@code key} using the plugin's default language. */
    protected String t(String key, Object... args) {
        return Messages.t(key, args);
    }

    /** Translate {@code key} and send it with the standard prefix. */
    protected void tp(CommandSender sender, String key, Object... args) {
        sender.sendMessage(PREFIX() + t(sender, key, args));
    }

    /** Translate the divider key and send it. */
    protected void td(CommandSender sender) {
        sender.sendMessage(DIV());
    }
}
