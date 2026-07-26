package dev.mcpm.command;

import dev.mcpm.McpmPlugin;
import dev.mcpm.model.ScannedPlugin;
import dev.mcpm.scanner.CustomPluginDetector;
import org.bukkit.command.CommandSender;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * {@code /mcpm custom} — manage the list of custom / private plugins
 * that aren't on any public repository.
 *
 * <h2>Why this exists</h2>
 * <p>Operators commonly run a mix of public (SpigotMC / Modrinth)
 * plugins and private ones they wrote themselves or obtained from a
 * private fork. The public ones mcpm can keep up to date
 * automatically; the private ones are the operator's responsibility
 * and need to be flagged so the operator (and {@code /mcpm syu})
 * can make informed decisions about core compatibility.</p>
 *
 * <h2>Subcommands</h2>
 * <ul>
 *   <li>{@code list}     — show each loaded plugin with the
 *       detector's verdict and the operator's overrides</li>
 *   <li>{@code mark <n>} — manually mark {@code <n>} as custom
 *       (persists to {@code config.yml:custom-plugins:manual-marks})</li>
 *   <li>{@code unmark <n>} — remove the manual mark</li>
 *   <li>{@code refresh}  — re-run the detector against the live
 *       plugin list</li>
 * </ul>
 *
 * <p>Marker persistence: a manual mark lives in
 * {@code config.yml:custom-plugins:manual-not-custom} (a list of
 * plugin ids the operator has confirmed as <em>not</em> custom, i.e.
 * "the heuristic was wrong, this is actually public"). Mark-as-custom
 * is implicit: the detector's verdict wins when there's no override.</p>
 */
public class CustomCommand extends McpmCommand {

    private final CustomPluginDetector detector;

    public CustomCommand(McpmPlugin plugin, CustomPluginDetector detector) {
        super(plugin);
        this.detector = detector;
    }

    @Override public String getName()         { return "custom"; }
    @Override public List<String> getAliases(){ return List.of(); }
    @Override public String getDescription()  { return "Manage custom / private plugin overrides"; }
    @Override public String getUsage()        { return "/mcpm custom <list|mark|unmark|refresh> [name]"; }
    @Override public String getPermission()   { return "mcpm.admin"; }

    @Override
    public void execute(CommandSender sender, String[] args) {
        if (args.length == 0) {
            prefixed(sender, "§cUsage: §f" + getUsage());
            return;
        }
        String sub = args[0].toLowerCase(Locale.ROOT);
        switch (sub) {
            case "list"          -> list(sender);
            case "mark"          -> mark(sender, args, false);
            case "mark-custom"   -> mark(sender, args, true);
            case "unmark"        -> unmark(sender, args, false);
            case "unmark-custom" -> unmark(sender, args, true);
            case "refresh"       -> refresh(sender);
            default -> prefixed(sender, "§cUnknown subcommand: §e" + sub
                    + "§c. Use: §flist | mark | mark-custom | unmark | unmark-custom | refresh");
        }
    }

    private void list(CommandSender sender) {
        List<ScannedPlugin> scanned = plugin.getPluginScanner().getLastScanResult();
        if (scanned == null || scanned.isEmpty()) {
            prefixed(sender, "§7No plugins scanned yet — restart the server first.");
            return;
        }
        div(sender);
        prefixed(sender, t(sender, "custom.list-title"));
        for (ScannedPlugin sp : scanned) {
            CustomPluginDetector.Decision d = detector.evaluate(sp);
            if (d.isCustom()) {
                prefixed(sender, t(sender, "custom.not-detected",
                        safeName(sp), d.reason(), safeName(sp)));
            } else {
                prefixed(sender, t(sender, "custom.detected-as",
                        safeName(sp), d.reason()));
            }
        }
        div(sender);
    }

    private void mark(CommandSender sender, String[] args, boolean asCustom) {
        if (args.length < 2) {
            prefixed(sender, "§cUsage: §f/mcpm custom "
                    + (asCustom ? "mark-custom" : "mark") + " <plugin-id>");
            return;
        }
        String name = args[1].toLowerCase(Locale.ROOT);
        String key   = asCustom ? "custom-plugins.manual-custom"
                                : "custom-plugins.manual-not-custom";
        if (asCustom) detector.markCustom(name);
        else          detector.markNotCustom(name);
        List<String> marks = plugin.getConfig().getStringList(key);
        if (!marks.contains(name)) {
            marks.add(name);
            plugin.getConfig().set(key, marks);
            plugin.saveConfig();
        }
        prefixed(sender, t(sender, "custom.marked", name));
    }

    private void unmark(CommandSender sender, String[] args, boolean asCustom) {
        if (args.length < 2) {
            prefixed(sender, "§cUsage: §f/mcpm custom "
                    + (asCustom ? "unmark-custom" : "unmark") + " <plugin-id>");
            return;
        }
        String name = args[1].toLowerCase(Locale.ROOT);
        String key   = asCustom ? "custom-plugins.manual-custom"
                                : "custom-plugins.manual-not-custom";
        if (asCustom) detector.unmarkCustom(name);
        else          detector.unmarkNotCustom(name);
        List<String> marks = new ArrayList<>(plugin.getConfig().getStringList(key));
        if (marks.remove(name)) {
            plugin.getConfig().set(key, marks);
            plugin.saveConfig();
        }
        prefixed(sender, t(sender, "custom.unmarked", name));
    }

    private void refresh(CommandSender sender) {
        List<ScannedPlugin> scanned = plugin.getPluginScanner().getLastScanResult();
        if (scanned == null) scanned = List.of();
        int n = 0;
        for (ScannedPlugin sp : scanned) {
            CustomPluginDetector.Decision d = detector.evaluate(sp);
            sp.setCustom(d.isCustom());
            n++;
        }
        prefixed(sender, t(sender, "custom.refreshed", n));
    }

    private static String safeName(ScannedPlugin sp) {
        String n = sp.getDisplayName();
        if (n == null || n.isBlank()) n = sp.getId();
        return n == null ? "(unknown)" : n;
    }

    @Override
    public List<String> tabComplete(CommandSender sender, String[] args) {
        if (args.length == 1) {
            return filter(List.of("list", "mark", "mark-custom",
                                  "unmark", "unmark-custom", "refresh"), args[0]);
        }
        if (args.length == 2) {
            String sub = args[0].toLowerCase(Locale.ROOT);
            if (sub.equals("mark") || sub.equals("mark-custom")
                    || sub.equals("unmark") || sub.equals("unmark-custom")) {
                List<ScannedPlugin> scanned = plugin.getPluginScanner().getLastScanResult();
                if (scanned == null) return List.of();
                return filter(scanned.stream().map(s -> safeName(s)).toList(), args[1]);
            }
        }
        return List.of();
    }

    /** Re-apply persisted manual marks to the detector. */
    public void reloadFromConfig() {
        List<String> notCustom = plugin.getConfig()
                .getStringList("custom-plugins.manual-not-custom");
        for (String m : notCustom) detector.markNotCustom(m);
        List<String> isCustom = plugin.getConfig()
                .getStringList("custom-plugins.manual-custom");
        for (String m : isCustom) detector.markCustom(m);
    }
}
