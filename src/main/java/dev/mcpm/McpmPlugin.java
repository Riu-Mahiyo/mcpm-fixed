package dev.mcpm;

import dev.mcpm.command.McpmCommandDispatcher;
import dev.mcpm.command.SudoManager.SudoConfig;
import dev.mcpm.core.CoreUpdater;
import dev.mcpm.model.ServerPlatform;
import dev.mcpm.scanner.RuntimeSnapshot;
import dev.mcpm.security.TrustManager;
import dev.mcpm.source.*;
import dev.mcpm.util.HttpClient;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.util.Map;

/**
 * MCPM — Minecraft Plugin Package Manager
 *
 * Rolling release, no fixed version number.
 * Supports: Paper, Folia, Spigot, Leaf, Leaves, Purpur
 */
public final class McpmPlugin extends JavaPlugin {

    private static McpmPlugin instance;

    private ServerPlatform   serverPlatform;
    private HttpClient       httpClient;
    private TrustManager     trustManager;
    private RepositoryManager repositoryManager;
    private CoreUpdater      coreUpdater;
    private dev.mcpm.util.PluginNameResolver pluginNameResolver;
    private dev.mcpm.scanner.PluginScanner   pluginScanner;
    private dev.mcpm.command.SudoManager     sudoManager;
    private dev.mcpm.rbac.RoleManager         roleManager;
    private dev.mcpm.scanner.CustomPluginDetector customDetector;
    private dev.mcpm.command.CustomCommand       customCommand;

    @Override
    public void onEnable() {
        instance = this;
        saveDefaultConfig();

        // ── Initialise i18n ──────────────────────────────────────────────────
        // Must happen *before* any McpmCommand helper runs, because the
        // base class resolves PREFIX / DIV lazily from the bundle.
        dev.mcpm.i18n.Messages.init(this,
                getConfig().getString("language", "en"));

        // ── Resolve plugins directory (single source of truth) ────────────────
        File pluginsDir = new File(getServer().getWorldContainer(),
                getConfig().getString("install.plugins-dir", "plugins"));

        // ── Clean up .jar.old upgrade remnants (Windows file-lock strategy) ───
        int cleaned = dev.mcpm.util.FileUtils.cleanupOldJars(pluginsDir);
        if (cleaned > 0) getLogger().info("[MCPM] Cleaned up " + cleaned + " .jar.old file(s).");

        // ── Detect server platform ────────────────────────────────────────────
        serverPlatform = ServerPlatform.detect(
                getServer().getName(), getServer().getVersion());
        getLogger().info("[MCPM] Server platform: " + serverPlatform.name());

        // ── HTTP client ───────────────────────────────────────────────────────
        int timeout = getConfig().getInt("network.timeout-ms", 8000);
        String ua   = getConfig().getString("network.user-agent",
                "MCPM/rolling (https://github.com/mcpm-dev/mcpm)");
        httpClient = new HttpClient(timeout, ua);
        long maxBytes = getConfig().getLong("security.max-download-bytes", 200L * 1024 * 1024);
        httpClient.setMaxDownloadBytes(maxBytes);

        // Per-host rate limits — prevent Cloudflare / API bans on high-frequency searches
        // spiget.org (SpigotMC mirror): Cloudflare blocks rapid bursts; 1.5 s is safe
        long spigetDelay = getConfig().getLong("network.rate-limit-ms.spiget", 1500L);
        long githubDelay = getConfig().getLong("network.rate-limit-ms.github", 500L);
        long modrinthDelay = getConfig().getLong("network.rate-limit-ms.modrinth", 300L);
        if (spigetDelay  > 0) httpClient.setHostRateLimit("spiget.org",        spigetDelay);
        if (githubDelay  > 0) httpClient.setHostRateLimit("api.github.com",     githubDelay);
        if (modrinthDelay > 0) httpClient.setHostRateLimit("api.modrinth.com",  modrinthDelay);

        String ghToken = getConfig().getString("repositories.github-token", "");
        if (!ghToken.isBlank()) httpClient.addDefaultHeader("Authorization", "Bearer " + ghToken);

        // ── Security ──────────────────────────────────────────────────────────
        trustManager = new TrustManager(getConfig(), getLogger());

        // ── Repositories ──────────────────────────────────────────────────────
        repositoryManager = new RepositoryManager(this, trustManager);
        registerBuiltinRepos();
        for (CustomRepository cr : CustomRepository.loadFromConfig(getConfig(), getLogger(), httpClient))
            repositoryManager.register(cr);

        // ── Core updater ──────────────────────────────────────────────────────
        coreUpdater = new CoreUpdater(this, httpClient);

        // ── Plugin name resolver ──────────────────────────────────────────────
        Map<String, String> userAliases = new java.util.LinkedHashMap<>();
        var aliasSection = getConfig().getConfigurationSection("plugin-aliases");
        if (aliasSection != null) {
            for (String key : aliasSection.getKeys(false))
                userAliases.put(key, aliasSection.getString(key, key));
        }
        pluginNameResolver = new dev.mcpm.util.PluginNameResolver(userAliases, getLogger());

        // ── Plugin scanner ────────────────────────────────────────────────────
        pluginScanner = new dev.mcpm.scanner.PluginScanner(this, pluginNameResolver);

        // Capture Bukkit runtime state NOW, on the main thread, before going async.
        // Bukkit.getPluginManager().getPlugins() is not async-safe.
        RuntimeSnapshot snapshot = RuntimeSnapshot.capture(getServer().getPluginManager().getPlugins());

        // Run disk scan async so server startup is not blocked on large installs.
        final File finalPluginsDir = pluginsDir;
        getServer().getScheduler().runTaskAsynchronously(this, () ->
                pluginScanner.scan(finalPluginsDir, repositoryManager.getInstalled(), snapshot));

        // ── Commands ──────────────────────────────────────────────────────────
        sudoManager = new dev.mcpm.command.SudoManager(getLogger(), sudoConfigAdapter());
        roleManager = new dev.mcpm.rbac.RoleManager(this, getLogger());
        customDetector = new dev.mcpm.scanner.CustomPluginDetector(repositoryManager, getLogger());
        customCommand = new dev.mcpm.command.CustomCommand(this, customDetector);
        customCommand.reloadFromConfig();
        McpmCommandDispatcher dispatcher = new McpmCommandDispatcher(this, sudoManager, roleManager);
        var cmd = getCommand("mcpm");
        if (cmd != null) {
            cmd.setExecutor(dispatcher);
            cmd.setTabCompleter(dispatcher);
        }

        // ── Auto-update scheduler ─────────────────────────────────────────────
        if (getConfig().getBoolean("auto-update.enabled", false)) {
            long intervalTicks = getConfig().getLong("auto-update.interval-minutes", 1440) * 60 * 20L;
            getServer().getScheduler().runTaskTimerAsynchronously(this, this::runAutoUpdate,
                    intervalTicks, intervalTicks);
            getLogger().info("[MCPM] Auto-update scheduled every "
                    + getConfig().getLong("auto-update.interval-minutes", 1440) + " min.");
        }

        // ── Self-tests (verbose mode only) ────────────────────────────────────
        // SemVerTest and PluginNameResolverTest are now real JUnit tests
        // (src/test/java/.../util/{SemVer,PluginNameResolver}Test.java) and
        // run under `mvn test`. We deliberately don't invoke them here so
        // the production hot path doesn't carry a test runner.
        if (getConfig().getBoolean("logging.verbose", false)) {
            dev.mcpm.util.SemVerTest.run(getLogger());
        }

        getLogger().info("╔══════════════════════════════════════╗");
        getLogger().info("║  MCPM – Minecraft Package Manager    ║");
        getLogger().info("║  Platform: " + pad(serverPlatform.name(), 26) + "║");
        getLogger().info("║  Repos:    " + pad(repositoryManager.getAll().size() + " loaded", 26) + "║");
        getLogger().info("╚══════════════════════════════════════╝");
    }

    @Override
    public void onDisable() {
        getLogger().info("[MCPM] Saving package database...");
        if (repositoryManager != null) repositoryManager.saveDatabase();
    }

    // ── Repo registration ──────────────────────────────────────────────────────

    private void registerBuiltinRepos() {
        repositoryManager.register(new SpigotMCRepository(getLogger(), httpClient, true));
        repositoryManager.register(new ModrinthRepository(getLogger(), httpClient, true));
        repositoryManager.register(new GitHubRepository(getLogger(), httpClient, true));

        String cfKey = getConfig().getString("repositories.curseforge-api-key", "");
        if (!cfKey.isBlank()) {
            HttpClient cfHttp = new HttpClient(
                    getConfig().getInt("network.timeout-ms", 8000),
                    getConfig().getString("network.user-agent", "MCPM/rolling"));
            repositoryManager.register(new CurseForgeRepository(getLogger(), cfHttp, true, cfKey));
            getLogger().info("[MCPM] CurseForge enabled.");
        } else {
            getLogger().info("[MCPM] CurseForge disabled (no API key in config).");
        }
    }

    // ── Auto-update task ───────────────────────────────────────────────────────

    private void runAutoUpdate() {
        var updates = repositoryManager.checkUpdates();
        if (updates.isEmpty()) return;
        getLogger().info("[MCPM] Auto-update: " + updates.size() + " update(s) available.");
        for (var u : updates) {
            String msg = "§8[§bMCPM§8] §eUpdate available: §f" + u.name()
                    + " §7" + u.currentVersion() + " §8→ §a" + u.latestVersion();
            getServer().getScheduler().runTask(this, () ->
                    getServer().getOperators().stream()
                            .filter(op -> op.isOnline())
                            .forEach(op -> op.getPlayer().sendMessage(msg)));
        }
    }

    // ── Getters ────────────────────────────────────────────────────────────────

    public static McpmPlugin getInstance()               { return instance; }
    public ServerPlatform    getServerPlatform()         { return serverPlatform; }
    public HttpClient        getHttpClient()             { return httpClient; }
    public TrustManager      getTrustManager()           { return trustManager; }
    public RepositoryManager getRepositoryManager()      { return repositoryManager; }
    public CoreUpdater       getCoreUpdater()             { return coreUpdater; }
    public dev.mcpm.util.PluginNameResolver getPluginNameResolver() { return pluginNameResolver; }
    public dev.mcpm.scanner.PluginScanner   getPluginScanner()      { return pluginScanner; }
    public dev.mcpm.command.SudoManager     getSudoManager()        { return sudoManager; }
    public dev.mcpm.rbac.RoleManager        getRoleManager()        { return roleManager; }
    public dev.mcpm.scanner.CustomPluginDetector getCustomDetector() { return customDetector; }
    public dev.mcpm.command.CustomCommand       getCustomCommand()   { return customCommand; }

    // ── Sudo password persistence ─────────────────────────────────────────────
    //
    // We write into config.yml's `sudo` section so the password hash survives
    // restarts. The hash is PBKDF2+SHA-256 with a per-install random salt;
    // the plaintext is never persisted.

    /**
     * Live read/write adapter so SudoManager can pull a fresh value on
     * every check. Not a snapshot — the underlying FileConfiguration is
     * the single source of truth, so {@code /mcpm reload} takes effect
     * immediately.
     */
    private SudoConfigAdapter sudoConfigAdapter() {
        return new SudoConfigAdapter(this);
    }

    /** Thin adapter from Bukkit's FileConfiguration to {@code SudoConfig}. */
    private static final class SudoConfigAdapter implements SudoConfig {
        private final McpmPlugin plugin;
        SudoConfigAdapter(McpmPlugin plugin) { this.plugin = plugin; }
        @Override public String getPasswordHash() {
            String v = plugin.getConfig().getString("sudo.password-hash", "");
            return v == null ? "" : v;
        }
        @Override public void setPasswordHash(String hash) {
            plugin.getConfig().set("sudo.password-hash", hash == null ? "" : hash);
        }
        @Override public int getSessionMinutes() {
            String v = plugin.getConfig().getString("sudo.session-minutes", "5");
            try { return Integer.parseInt(v == null ? "5" : v.trim()); }
            catch (NumberFormatException e) { return 5; }
        }
    }

    /** Persist a freshly-hashed sudo password. */
    public void saveSudoHash(String hash) {
        getConfig().set("sudo.password-hash", hash);
        saveConfig();
    }

    /** Clear the sudo password (sudo becomes unavailable). */
    public void clearSudoPassword() {
        getConfig().set("sudo.password-hash", "");
        saveConfig();
    }

    // ── Utility ────────────────────────────────────────────────────────────────

    private String pad(String s, int width) {
        if (s.length() >= width) return s.substring(0, width);
        return s + " ".repeat(width - s.length());
    }
}
