# MCPM — Minecraft Plugin Package Manager

> `apt install` for your Minecraft server.

MCPM brings a real package-manager experience to server administration.
Install, update, rollback, and manage plugins — and the server core itself —
all from a single in-game command.

---

## Quick start

```
/mcpm install residence
/mcpm install EssentialsX --source modrinth
/mcpm search economy
/mcpm list
/mcpm update --all
/mcpm rollback worldedit
/mcpm core info
```

---

## Supported servers

| Server | Install | Core update |
|--------|---------|-------------|
| **Paper** | ✅ | ✅ PaperMC API |
| **Folia** | ✅ Folia-tagged only | ✅ PaperMC API |
| **Spigot** | ✅ | ⚠️ BuildTools only |
| **Purpur** | ✅ | ✅ PurpurMC API |
| **Leaf** | ✅ | ✅ GitHub Releases |
| **Leaves** | ✅ | ✅ GitHub Releases |

### Folia compatibility enforcement

MCPM detects the running platform and **blocks** installation of
incompatible plugins by default:

- On **Folia**: only plugins tagged `folia` are allowed.
- On **Paper/Spigot/etc.**: Folia-exclusive plugins are filtered out.

Override with `compatibility.enforce-platform: false` in `config.yml`.

---

## Repository sources

| Source | API | Auth required |
|--------|-----|---------------|
| **SpigotMC** | Spiget API (spiget.org) | No |
| **Modrinth** | Official API v2 | No |
| **CurseForge** | CurseForge Core API | API key (free) |
| **GitHub** | GitHub REST API | Optional token |
| **Custom** | MCPM Repo Protocol v1 | Optional |

### Custom repository protocol

Host your own plugin repo. Expose a JSON endpoint:

```
GET https://plugins.example.com/index.json
```

```json
{
  "protocol": 1,
  "name": "My Server Plugins",
  "plugins": [
    {
      "id": "myplugin",
      "name": "MyPlugin",
      "description": "Does cool stuff",
      "author": "Dev",
      "versions": [
        {
          "version": "1.2.0",
          "download_url": "https://example.com/myplugin-1.2.0.jar",
          "checksum": "sha256:abc123...",
          "size": 204800,
          "mc_versions": ["1.21"],
          "platforms": ["paper", "spigot"],
          "dependencies": ["vault@1.7"],
          "conflicts": [],
          "published_at": 1712345678,
          "changelog": "Fixed lag on startup"
        }
      ]
    }
  ]
}
```

Add to `config.yml`:

```yaml
repositories:
  custom:
    myserver:
      url: "https://plugins.example.com"
      name: "My Server Plugins"
      auth-header: ""
      trusted: true
```

---

## Commands

| Command | Description |
|---------|-------------|
| `/mcpm install <n> [--source ...]` | Install a plugin |
| `/mcpm remove <n>` | Remove a plugin (backup kept) |
| `/mcpm search <query> [--source ...]` | Search all sources |
| `/mcpm update [<n>\|--all]` | Check for updates |
| `/mcpm list` | List installed packages |
| `/mcpm info <n>` | Show package details |
| `/mcpm lock <n>` | Pin to current version |
| `/mcpm unlock <n>` | Allow updates again |
| `/mcpm rollback <n>` | Restore previous version |
| `/mcpm repo list` | Show repository status |
| `/mcpm repo update` | Refresh custom repo indexes |
| `/mcpm repo trust <id>` | Add to trusted repos |
| `/mcpm core info` | Show core + update status |
| `/mcpm core update` | Download latest core build |
| `/mcpm help [cmd]` | Show help |

---

## Security

```yaml
security:
  verify-checksums: true        # SHA-256 verified after every download
  require-trusted-repos: false  # Restrict installs to trusted repos only
  trusted-repos:
    - spigotmc
    - modrinth
    - github
    - curseforge
```

When `verify-checksums: true` (default), MCPM verifies the downloaded jar
against the SHA-256 provided by the repository.  If they don't match, the
file is deleted and the install fails.

---

## Dependency resolution

MCPM automatically resolves and installs plugin dependencies:

```
/mcpm install SomePlugin
→ Resolving dependencies...
  • Vault v1.7
  • ProtocolLib v5.1
  • SomePlugin v2.3
→ Installing 3 packages...
```

Uses Kahn's topological sort algorithm.  Circular dependencies are detected
and reported as errors.

---

## Architecture

```
dev.mcpm/
├── McpmPlugin.java                    Main class, wires subsystems
├── model/
│   ├── ServerPlatform                 Folia/Paper/Spigot/… + compatibility matrix
│   ├── PluginPlatform                 Per-plugin platform declaration
│   ├── PluginEntry                    Rich plugin metadata
│   ├── PluginVersion                  Version with deps/conflicts/checksum/size
│   ├── Dependency                     Typed dependency (required/optional)
│   ├── InstallRecord                  DB row: version, checksum, lock, backup
│   └── RepoIndex                      MCPM custom repo protocol v1 schema
├── source/
│   ├── PluginRepository               Strong interface: search/getVersions/download
│   ├── AbstractRepository             Shared download + checksum logic
│   ├── SpigotMCRepository             Spiget API
│   ├── ModrinthRepository             Modrinth API v2
│   ├── CurseForgeRepository           CurseForge Core API
│   ├── GitHubRepository               GitHub Search + Releases
│   ├── CustomRepository               MCPM Repo Protocol v1
│   └── RepositoryManager              Orchestrator, install/remove/rollback, YAML DB
├── resolver/
│   └── DependencyResolver             Kahn topological sort + conflict detection
├── security/
│   └── TrustManager                   Trusted-repo whitelist + checksum policy
├── core/
│   └── CoreUpdater                    Paper/Folia/Purpur/Leaf/Leaves core updates
├── command/
│   ├── McpmCommand                    Base class for all subcommands
│   ├── McpmCommandDispatcher          Router: /mcpm → subcommand
│   ├── InstallCommand                 /mcpm install
│   ├── RemoveCommand                  /mcpm remove
│   ├── SearchCommand                  /mcpm search
│   ├── UpdateCommand                  /mcpm update
│   ├── ListCommand                    /mcpm list
│   ├── InfoCommand                    /mcpm info
│   ├── LockCommand                    /mcpm lock|unlock
│   ├── RollbackCommand                /mcpm rollback
│   ├── RepoCommand                    /mcpm repo
│   ├── CoreCommand                    /mcpm core
│   └── HelpCommand                    /mcpm help
└── util/
    ├── HttpClient                     HTTP GET + atomic binary download
    ├── ChecksumUtil                   SHA-256 file/byte-array hashing
    ├── JsonUtil                       Zero-dependency JSON parser
    └── FileUtils                      Backup + format helpers
```

---

## Build

Requires **Java 17** and **Maven 3.8+**.

```bash
mvn package -DskipTests
# Output: target/mcpm-<yyyyMMdd-HHmm>.jar
```

Drop the jar into your server's `plugins/` directory and restart.

---

## Internationalisation

MCPM ships with native translations for four languages:

| Code | Language        | Status        |
|------|-----------------|---------------|
| `en` | English         | bundled (default) |
| `zh` | 简体中文         | bundled       |
| `ja` | 日本語           | bundled       |
| `de` | Deutsch         | bundled       |

Any other language code silently falls back to English. To add a new
translation, drop a `messages_<code>.properties` file into the classpath
and it will be picked up on the next reload — no recompile needed.

### Resolution order

1. **Player client locale** — detected via the Bukkit/Paper `getLocale()`
   API (requires the player to be online; Paper 1.12+ / Spigot 1.16+).
2. **Plugin default** — `language: "…"` in `config.yml`.
3. **Bundled English** — always last.

### Adding a new language

Create `src/main/resources/messages_<code>.properties` with the same
keys as `messages.properties`. Use `{0}`, `{1}` … for positional
placeholders and `''` to escape a literal apostrophe. The reload command
will pick it up without a server restart.

```properties
# Example: messages_fr.properties
prefix             = §8[§bMCPM§8]§r
error.no-permission = §cVous n'avez pas la permission d'utiliser cette commande.
```

### Code-side API

`dev.mcpm.command.McpmCommand` exposes three helpers:

```java
t(key, args...)              // translated string, no prefix, no send
tp(sender, key, args...)     // translated + send with [MCPM] prefix
td(sender)                   // translated divider line
```

All commands in this project are being migrated to use these helpers —
once migrated, the `sender.sendMessage("…hard-coded…")` calls are
replaced with `tp(sender, "key", args)`.

---

## Rolling release

MCPM uses a rolling release model — no version numbers, just date-stamped builds.
The `rolling` GitHub Release tag always points to the latest build from `main`.

---

## License

GPLv3
