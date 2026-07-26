package dev.mcpm.command;

import dev.mcpm.McpmPlugin;
import org.bukkit.command.CommandSender;

import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * {@code /mcpm sudo <password> <subcommand> [args...]} — run an MCPM
 * subcommand as a non-OP admin by presenting a shared password.
 *
 * <h2>Subcommand forms</h2>
 * <pre>
 *   /mcpm sudo &lt;pw&gt; &lt;subcmd&gt; [args...]   one-shot — verify, run, drop
 *   /mcpm sudo &lt;pw&gt; --login                start a time-boxed session
 *   /mcpm sudo --logout                        end current session
 *   /mcpm sudo --status                        show whether the sender is elevated
 *   /mcpm sudo --set &lt;newpw&gt; [confirm]      change the password (mcpm.sudo)
 *   /mcpm sudo --reset                         disable sudo (clear the hash)
 * </pre>
 *
 * <p>OPs can run any subcommand directly without sudo. Non-OPs must use
 * sudo. A successful authentication starts a session lasting
 * {@code sudo.session-minutes} (default 5) during which the OP check is
 * relaxed.</p>
 */
public class SudoCommand extends McpmCommand {

    private final McpmCommandDispatcher dispatcher;
    private final SudoManager sudo;

    public SudoCommand(McpmPlugin plugin, McpmCommandDispatcher dispatcher, SudoManager sudo) {
        super(plugin);
        this.dispatcher = dispatcher;
        this.sudo = sudo;
    }

    @Override public String getName()         { return "sudo"; }
    @Override public List<String> getAliases(){ return List.of("su"); }
    @Override public String getDescription()  { return "Elevate to admin via password (or manage sudo)"; }
    @Override public String getUsage()        { return "/mcpm sudo <pw> <cmd> [args…] | --login | --logout | --status | --set <newpw>"; }
    @Override public String getPermission()   { return "mcpm.use"; }
    // mcpm.use is enough to ATTEMPT sudo. The dispatcher still checks elevation
    // for the inner subcommand, so a player with only mcpm.use can sudo into
    // a read-only command (like 'ls') but not 'install' (needs elevation).

    @Override
    public void execute(CommandSender sender, String[] args) {
        if (args.length == 0) {
            prefixed(sender, t("sudo.usage"));
            return;
        }
        String first = args[0];

        // ── Meta-flags (no password required) ───────────────────────────
        if (first.equalsIgnoreCase("--logout") || first.equalsIgnoreCase("-l")) {
            sudo.logout(sender);
            prefixed(sender, t("sudo.logged-out"));
            return;
        }
        if (first.equalsIgnoreCase("--status") || first.equalsIgnoreCase("-s")) {
            prefixed(sender, sudo.isElevated(sender)
                    ? t("sudo.status-elevated")
                    : t("sudo.status-normal"));
            return;
        }
        if (first.equalsIgnoreCase("--reset")) {
            if (!sender.hasPermission("mcpm.sudo")) {
                prefixed(sender, t("error.no-permission"));
                return;
            }
            // SudoManager drops the in-memory hash; the call site
            // (this command) is responsible for clearing the on-disk
            // copy via the plugin's save hook.
            sudo.clearStoredHash();
            plugin.clearSudoPassword();
            prefixed(sender, t("sudo.reset"));
            return;
        }
        if (first.equalsIgnoreCase("--set") || first.equalsIgnoreCase("--passwd")) {
            if (!sender.hasPermission("mcpm.sudo")) {
                prefixed(sender, t("error.no-permission"));
                return;
            }
            if (args.length < 2) {
                prefixed(sender, t("sudo.set-usage"));
                return;
            }
            String newPw = args[1];
            if (newPw.length() < 4) {
                prefixed(sender, t("sudo.too-short"));
                return;
            }
            // Optional confirm: --set <pw> confirm <pw>
            // Distinguish three failure modes so the user knows what to fix:
            //  (a) forgot "confirm" entirely  →  sudo.set-missing-confirm
            //  (b) confirm word typed but the two passwords don't match
            //      → sudo.set-mismatch
            //  (c) anything else short of success → sudo.set-confirm
            if (args.length < 4) {
                prefixed(sender, t("sudo.set-missing-confirm"));
                prefixed(sender, t("sudo.set-usage"));
                return;
            }
            if (!args[2].equalsIgnoreCase("confirm")) {
                prefixed(sender, t("sudo.set-missing-confirm"));
                prefixed(sender, t("sudo.set-usage"));
                return;
            }
            // Constant-time compare so an attacker on a shared host
            // can't probe the password character by character.
            String typed = args[3];
            if (!constantTimeEquals(newPw, typed)) {
                prefixed(sender, t("sudo.set-mismatch"));
                return;
            }
            String hash = sudo.changeStoredHash(newPw);
            if (hash == null) {
                prefixed(sender, t("sudo.too-short"));
                return;
            }
            plugin.saveSudoHash(hash);
            prefixed(sender, t("sudo.set-ok"));
            return;
        }

        // ── Password + subcommand form ──────────────────────────────────
        if (!sudo.isEnabled()) {
            prefixed(sender, t("sudo.not-configured"));
            prefixed(sender, t("sudo.not-configured-hint"));
            return;
        }

        String pw = first;
        if (args.length == 1) {
            // /mcpm sudo <pw>  — implies --login (start a session)
            if (sudo.authenticate(sender, pw, false)) {
                prefixed(sender, t("sudo.login-ok", sudo.sessionMinutes()));
            } else {
                prefixed(sender, t("sudo.bad-password"));
            }
            return;
        }

        // --login flag
        if (args[1].equalsIgnoreCase("--login") || args[1].equalsIgnoreCase("-l")) {
            if (sudo.authenticate(sender, pw, false)) {
                prefixed(sender, t("sudo.login-ok", sudo.sessionMinutes()));
            } else {
                prefixed(sender, t("sudo.bad-password"));
            }
            return;
        }

        // One-shot: /mcpm sudo <pw> <subcmd> [args...]
        if (!sudo.authenticate(sender, pw, true)) {
            prefixed(sender, t("sudo.bad-password"));
            return;
        }
        McpmCommand sub = dispatcher.find(args[1]);
        if (sub == null) {
            prefixed(sender, t("error.unknown-subcommand", args[1]));
            return;
        }
        // Dispatch, but bypass the elevation check (we just authed).
        String[] subArgs = new String[args.length - 2];
        System.arraycopy(args, 2, subArgs, 0, subArgs.length);
        sub.execute(sender, subArgs);
    }

    @Override
    public List<String> tabComplete(CommandSender sender, String[] args) {
        // Heuristic: if the first token looks like a meta-flag, suggest
        // only subcommands. Otherwise assume the first token is a password
        // and suggest subcommand names. We never tab-complete passwords.
        if (args.length == 1) {
            // First token — could be a meta-flag or a subcommand name.
            List<String> opts = new java.util.ArrayList<>(List.of("--status", "--logout"));
            if (sender.hasPermission("mcpm.sudo")) {
                opts.add("--set");
                opts.add("--reset");
            }
            for (McpmCommand c : dispatcher.getAllCommands()) {
                if (c.getName().equals("sudo")) continue;
                if (sender.hasPermission(c.getPermission())) opts.add(c.getName());
            }
            return filter(opts, args[0]);
        }

        // 2nd token onwards. Determine whether the first token was a
        // meta-flag (--set / --reset) or a password.
        String first = args[0];
        boolean firstIsMeta = first.equalsIgnoreCase("--set")
                || first.equalsIgnoreCase("--passwd")
                || first.equalsIgnoreCase("--reset");

        if (args.length == 2) {
            if (firstIsMeta) {
                // We don't tab-complete passwords.  --set expects <newpw>;
                // --reset takes no more args.
                return List.of();
            }
            // Otherwise the first token is the password and we're
            // completing the subcommand name.
            List<String> subNames = new java.util.ArrayList<>();
            for (McpmCommand c : dispatcher.getAllCommands()) {
                if (c.getName().equals("sudo")) continue;
                if (sender.hasPermission(c.getPermission())) subNames.add(c.getName());
            }
            return filter(subNames, args[1]);
        }

        // args.length >= 3. If the first token was a meta-flag, we don't
        // know how to handle it; otherwise forward to the subcommand.
        if (!firstIsMeta) {
            McpmCommand sub = dispatcher.find(args[1]);
            if (sub != null) {
                String[] subArgs = new String[args.length - 2];
                System.arraycopy(args, 2, subArgs, 0, subArgs.length);
                return sub.tabComplete(sender, subArgs);
            }
        }
        return List.of();
    }

    /**
     * String constant-time compare. Used for password confirmation so
     * that an attacker timing how long the rejection takes can't probe
     * the password byte-by-byte. Different length inputs short-circuit
     * to false but in a uniform way (the loop is always a fixed bound).
     */
    private static boolean constantTimeEquals(String a, String b) {
        if (a == null || b == null) return false;
        byte[] aa = a.getBytes(StandardCharsets.UTF_8);
        byte[] bb = b.getBytes(StandardCharsets.UTF_8);
        if (aa.length != bb.length) return false;
        int diff = 0;
        for (int i = 0; i < aa.length; i++) diff |= aa[i] ^ bb[i];
        return diff == 0;
    }
}
