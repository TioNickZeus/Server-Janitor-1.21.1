# Server Janitor (`1.21.1` NeoForge)

**Server Janitor** is a lightweight, **100% server-side** and **zero-mixin** cleanup and lag-control mod for Minecraft `1.21.1` on NeoForge. Unmodified vanilla and modpack clients can connect without installing the mod.

> **Project Status**: Phase 0 (Scaffolding, Governance & Architectural Guardrails). Feature implementation follows the phased plan in [`IMPLEMENTATION_PLAN.md`](IMPLEMENTATION_PLAN.md).

---

## Planned v1.0 Features

1. **Scheduled Ground Item Cleanup**: Real-time monotonic countdowns, configurable broadcast channel (chat / action bar), minimum item age protection, and `age < 0` immortal/display item immunity.
2. **Flexible Item Protection Whitelist**: Protect items by exact ID (`minecraft:nether_star`), mod namespace (`sophisticatedbackpacks:*`), or tag (`#minecraft:shulker_boxes`), plus renamed, enchanted, and non-empty container checks — editable in TOML or in-game via `/janitor protect`.
3. **Ephemeral Trash Vault (`/janitor trash`)**: Captures non-ignored items from the latest scheduled/fallback sweep into a 54-slot RAM buffer viewable by OPs (`level >= 2`) via a native vanilla chest UI, while discarding common bulk clutter (`cobblestone`, `dirt`, etc.) directly.
4. **Selective Emergency Item Cleanup**: Monitors native server MSPT (`>= 50ms` sustained) and `ItemEntity` stack count (`> 500`), removing **only** dominant clutter items while preserving protected drops.
5. **Entity Cleanup, Hotspot Detection & Staff Escalation**: Periodic/on-demand cleanup via an explicit vanilla hostile mob whitelist, all-entity chunk hotspot alerts with clickable `[Teleport]` and `[Clean Chunk]` actions for OPs, and a 60s Strategy B fallback with optional chunk excess trimming and anti-loop backoff.
6. **Prevent-Only Villager Limit (Opt-In)**: Configurable `RADIUS` (`20` per `32` blocks) or `CHUNK` limits (disabled by default to coexist cleanly with mods like ServerCore).
7. **Server-Side Customizable Languages**: Built-in `en_us` and `pt_br` templates automatically extracted to `config/serverjanitor/lang/` for admin editing and `/janitor reload`.

---

## Requirements

- **Minecraft**: `1.21.1`
- **NeoForge**: `21.1.265`+
- **Java**: `21` (`Temurin` recommended)
- **Client Installation**: Not required (100% server-side; also supports Singleplayer/LAN for local testing).

---

## Building & Testing

```bash
# Compile main sources with strict -Xlint:all checks
./gradlew compileJava --no-daemon

# Run automated guardrail and unit tests
./gradlew test --no-daemon

# Full build + JAR packaging
./gradlew build --no-daemon --stacktrace
```

---

## Documentation

- [`IMPLEMENTATION_PLAN.md`](IMPLEMENTATION_PLAN.md) — Self-contained technical specification and phased delivery plan.
- [`ARCHITECTURE.md`](ARCHITECTURE.md) — Single Source of Truth (SSOT) for packages, status tags, and invariants.
- [`AGENT.md`](AGENT.md) — Operating standards, Git Flow, and surgical editing rules.
- [`ROADMAP.md`](ROADMAP.md) — Milestone tracking (v1.0 & v2.0 container break protection).
- [`KNOWN_ISSUES.md`](KNOWN_ISSUES.md) — Accepted v1 trade-offs and edge-case triage.
- [`CHANGELOG.md`](CHANGELOG.md) — Version history.

---

## License

Licensed under **CC-BY-NC-4.0**. Non-commercial use and modifications are permitted with attribution; commercial resale is prohibited.
