# ARCHITECTURE.md — Server Janitor

> **Single Source of Truth (SSOT)** for Server Janitor's technical architecture and design decisions.  
> Every AI agent, contributor, or maintainer must read this document (and [`IMPLEMENTATION_PLAN.md`](IMPLEMENTATION_PLAN.md)) before modifying code.  
> **Last updated**: December 2026 — Phase 4 (Villager Limit, Commands & Hardening)

---

## 1. Overview and Scope

| Field | Value |
| :--- | :--- |
| **Mod ID** | `serverjanitor` |
| **Display Name** | Server Janitor |
| **Base Package** | `com.tio.serverjanitor` |
| **Minecraft / Loader** | `1.21.1` / NeoForge `21.1.265` (`net.neoforged.moddev` `2.0.149`) |
| **Java / Mappings** | Java `21` (`Temurin`) / Parchment `2024.11.17` |
| **Config Type** | `ModConfig.Type.COMMON` (`config/serverjanitor-common.toml`) |
| **License** | `CC-BY-NC-4.0` |
| **Execution** | **100% Server-Side** (Dedicated Server + Singleplayer/LAN integrated; pure vanilla clients connect with no client mod) |
| **Mixin Policy (v1)** | **100% Zero-Mixin** |

### Status Tags Convention
Every subsystem in this document carries an explicit status tag to prevent doc-code drift:
- `[Wired]`: Implemented, registered, and active at runtime or in CI.
- `[Partial]`: Implemented in part; remaining wiring noted explicitly.
- `[Planned]`: Specified in [`IMPLEMENTATION_PLAN.md`](IMPLEMENTATION_PLAN.md), not yet implemented in `src/main/java`.

---

## 2. Package Map & Side Distribution

### Current (`[Wired]` in Phases 0–4)
```text
com.tio.serverjanitor/
├── ServerJanitor.java                  <- [Wired] @Mod entrypoint (COMMON config + lifecycle/villager/command listeners)
├── runtime/
│   ├── ServerJanitorRuntime.java       <- [Wired] Per-MinecraftServer container (no static singletons)
│   └── ServerLifecycleHandler.java     <- [Wired] ServerAboutToStart / Tick / Stopping / Stopped
├── config/
│   ├── JanitorConfig.java              <- [Wired] ModConfigSpec.Type.COMMON + safe protect-list mutation
│   ├── ConfigSnapshot.java             <- [Wired] Immutable pre-compiled record (ModConfigEvent)
│   └── ResourceMatcher.java            <- [Wired] Generic matcher (id, modid:*, #tag)
├── cleanup/
│   ├── ItemCleanupService.java         <- [Wired] Scheduled, selective & fallback item cleanup + protection filters
│   ├── CleanupTrashVault.java          <- [Wired] Ephemeral 54-slot RAM vault + vanilla ChestMenu for OPs
│   └── EntityCleanupService.java       <- [Wired] Whitelisted hostile cleanup, chunk cleanup, Strategy B cap
├── monitor/
│   ├── LagMonitorService.java          <- [Wired] Native MSPT, item counts, per-chunk/type hotspot scans
│   ├── EmergencyCoordinator.java       <- [Wired] State machine: Selective -> Staff Alert -> 60s Fallback + Ack + Anti-Loop
│   └── StaffAlertService.java          <- [Wired] OP (>= 2) alerts with [Teleport] and [Clean Chunk] buttons
├── villager/
│   ├── VillagerLimitService.java       <- [Wired] Prevent-only villager density limiter (RADIUS / CHUNK) + travel exemptions
│   └── VillagerLimitEventHandler.java  <- [Wired] BabyEntitySpawn, LivingConversion.Pre, FinalizeSpawn, TravelToDimension, EntityJoinLevel
├── command/
│   └── JanitorCommand.java             <- [Wired] Brigadier /janitor command tree
├── lang/
│   ├── LangRepository.java             <- [Wired] config/serverjanitor/lang/*.json extraction/merge
│   └── MessageService.java             <- [Wired] Server-side '&' colors, placeholders, clickable components
└── util/
    ├── SafeExecution.java              <- [Wired] Rate-limited tick/event exception guard
    └── TimeSource.java                 <- [Wired] Injectable monotonic clock with delta clamping

src/main/resources/assets/serverjanitor/lang/
├── en_us.json                          <- [Wired] Complete English localization keys
└── pt_br.json                          <- [Wired] Complete Brazilian Portuguese localization keys

src/test/java/com/tio/serverjanitor/
├── guardrail/
│   ├── SideSafetyGuardrailTest.java        <- [Wired] Enforces zero client imports & zero mixins in v1
│   └── TranslationParityGuardrailTest.java <- [Wired] Enforces en_us/pt_br key & placeholder parity
├── util/                               <- [Wired] TimeSourceTest, SafeExecutionTest
├── config/                             <- [Wired] ResourceMatcherTest, ConfigSnapshotTest, JanitorConfigSpecTest
├── cleanup/                            <- [Wired] CleanupTrashVaultTest, ItemCleanupServiceTest, EntityCleanupServiceTest
├── monitor/                            <- [Wired] LagMonitorServiceTest, StaffAlertServiceTest, EmergencyCoordinatorTest
├── villager/                           <- [Wired] VillagerLimitServiceTest
├── command/                            <- [Wired] JanitorCommandTest
├── lang/                               <- [Wired] LangRepositoryTest, MessageServiceTest
└── runtime/                            <- [Wired] ServerJanitorRuntimeTest
```

### Target Future Layout (`[Planned]` v2.0+)
- Reserved for v2+: `container/` and `compat/` (do not create empty packages in v1).

### Side Distribution Rules
| Scope | Side | Rule |
| :--- | :--- | :--- |
| All `src/main/java` packages | **SERVER-SAFE / COMMON** | Never import `net.minecraft.client.*`, `net.neoforged.neoforge.client.*`, `Dist.CLIENT`, or `RegisterClientPayloadHandlersEvent`. Never register blocks, items, tabs, entities, screens, or custom network payloads. |

---

## 3. Subsystem Status & Specifications

1. **Mod Entrypoint & Build Pipeline `[Wired]`**:
   - [`ServerJanitor.java`](src/main/java/com/tio/serverjanitor/ServerJanitor.java) initializes the mod cleanly with zero synced registries and zero client classes.
   - [`build.gradle`](build.gradle) enforces `-Xlint:all`, JUnit 5 (`5.10.2`), `neoForge.unitTest`, and configuration-cache compatibility.
2. **Core Runtime & Lifecycle (`runtime/`, `util/`) `[Wired]`**:
   - `ServerJanitorRuntime` scoped per `MinecraftServer`; created on server start and disposed on server stop.
   - `SafeExecution` wraps tick/event logic with log rate-limiting; `TimeSource` provides injectable monotonic `Util.getMillis()` with clamped single-tick deltas.
3. **Configuration & Matcher (`config/`) `[Wired]`**:
   - `ModConfig.Type.COMMON` (`config/serverjanitor-common.toml`) compiled into immutable `ConfigSnapshot` on `ModConfigEvent.Loading`/`Reloading`, with `ConfigSnapshot.DEFAULTS` fallback when `!SPEC.isLoaded()`.
   - `ResourceMatcher<T>` supports exact IDs, `modid:*` wildcards, and `#tag` (including NeoForge 1.21.1 `c:` common tags).
4. **Server-Side Localization (`lang/`) `[Wired]`**:
   - Extracts bundled `en_us.json` and `pt_br.json` to `config/serverjanitor/lang/` if missing (preserving admin edits), merges external overrides over JAR defaults, supports `&` color codes and `{placeholders}`, and provides `MessageService` delivery helpers.
5. **Scheduled Item Cleanup, Protection & Trash Vault (`cleanup/`) `[Wired]`**:
   - Iterates loaded `ItemEntity`s via `ServerLevel#getEntities(EntityType.ITEM, ...)` (never loads chunks). Skips `age < 0` immortal/display items, items younger than `minItemAgeSeconds`, and items matching `protectedItems`, custom names, enchantments, or non-empty containers.
   - Non-ignored removed items (`!trashIgnoredItems`) are captured in `CleanupTrashVault` (54-slot ephemeral RAM buffer replaced on the next sweep, viewable by OP `level >= 2` via `/janitor trash` using vanilla `ChestMenu.sixRows`).
6. **Entity Cleanup, Hotspot Detection & Strategy B Emergency Escalation (`cleanup/`, `monitor/`) `[Wired]`**:
   - Periodic and on-demand cleanup uses an explicit whitelist of 17 spawn-heavy vanilla hostile mobs (excluding `zombie_villager` and `ghast`).
   - `LagMonitorService` reads native `MinecraftServer#getAverageTickTimeNanos()`, counts `ItemEntity` stacks (`> 500`), and scans all loaded entities per `(Dimension, ChunkPos)` and `EntityType<?>`.
   - Dominant items trigger selective emergency cleanup; unresolved critical MSPT alerts OPs (`level >= 2`) with `[Teleport]` (`RUN_COMMAND` -> `/janitor tp ...`, activating `staffAck`) and `[Clean Chunk]` (`SUGGEST_COMMAND` -> `/janitor clean chunk ...`).
   - If no OP responds within `fallbackDelaySeconds` (60s), Strategy B runs: non-protected items -> whitelisted entities -> optional per-chunk hard cap (`> 100` trimmed to `30`) while respecting the inviolable entity protection list, plus anti-loop backoff.
7. **Villager Limit (`villager/`) `[Wired]`**:
   - Prevent-only (`enabled = false` by default, `RADIUS` 20 per 32 blocks or `CHUNK`), intercepting `BabyEntitySpawnEvent`, `LivingConversionEvent.Pre` (with 200-tick conversion retry backoff), `FinalizeSpawnEvent` (deferring `BREEDING` to join), `EntityTravelToDimensionEvent` (exempting portal transfers), and non-disk `EntityJoinLevelEvent` while allowing natural worldgen.
8. **Commands (`/janitor`) (`command/`) `[Wired]`**:
   - Public (`level >= 0`): `/janitor next`.
   - Staff (`level >= 2`): `status`, `inspect`, `clean items|entities|chunk`, `trash`, `protect add|remove|list`, `tp`, `ack`, `reload`.
9. **Container Break Protection (`container/`, `compat/`) `[Planned — v2.0]`**:
   - `BlockEvent.BreakEvent` + `Capabilities.ItemHandler.BLOCK` short-circuit drop estimator for high-capacity containers (e.g., *Sophisticated Storage*).

---

## 4. Core Invariants (Must Match `AGENT.md` §1)

1. **100% Server-Side Execution & Vanilla Client Compatibility**: Zero client classes, renderers, screens, packets, or synced registries.
2. **Zero-Mixin Policy (v1)**: No Mixin configs or mixin classes in v1; rely strictly on NeoForge events and vanilla server APIs.
3. **No Static Runtime Singletons / No World State Leaks**: All mutable runtime state lives inside `ServerJanitorRuntime` scoped to a single `MinecraftServer`.
4. **Zero Server Crash Policy**: Wrap tick loops and event handlers in `SafeExecution`; guard config reads with `SPEC.isLoaded()` / `ConfigSnapshot.DEFAULTS`.
5. **Zero Heavy Tick Work**: Read only pre-compiled `ConfigSnapshot` in tick/event paths; run entity/hotspot scans on spaced intervals, never every tick, and never force chunk loads.
6. **Monotonic Timing (`TimeSource` / `Util.getMillis()`)**: All intervals, countdowns, cooldowns, and escalation windows use monotonic time with clamped tick deltas.
7. **Inviolable Entity & Item Protections**: Never automatically remove players, `#c:bosses`, named mobs, tamed animals, player vehicles/passengers, `neverRemoveEntities`, or `age < 0` immortal items.
8. **Server-Side Localization & Key Parity**: Resolve all player-facing text on the server with `&` color translation and keep `en_us.json` and `pt_br.json` in exact key and placeholder parity.
9. **Additive & Backward-Compatible Configs/Commands**: Preserve existing TOML keys, defaults, and command contracts across minor versions.
10. **Anti-Drift Documentation Discipline**: Keep `ARCHITECTURE.md` status tags (`[Wired]`/`[Partial]`/`[Planned]`), `KNOWN_ISSUES.md`, `CHANGELOG.md`, and config comments synchronized with code in the same change.

---

## 5. Testing & Verification Strategy

- **Build & Compiler Hygiene**: `./gradlew compileJava --no-daemon` must pass with zero warnings under `-Xlint:all`.
- **Automated Guardrails (`./gradlew test`)**:
  - `SideSafetyGuardrailTest`: scans `src/main/java` for forbidden client imports/`Dist.CLIENT` and verifies `neoforge.mods.toml` has no active `[[mixins]]`.
  - `TranslationParityGuardrailTest`: verifies identical keys, non-blank values, and identical `{placeholder}` sets between `en_us.json` and `pt_br.json`.
- **Unit & FML Tests (Phases 1–4)**: Pure JUnit 5 tests for `ResourceMatcher`, `ConfigSnapshot`, `TimeSource` schedulers, `CleanupTrashVault`, `EmergencyCoordinator` state machine, and FML tests for `JanitorConfig.SPEC` and Brigadier commands.
- **Full Artifact Build**: `./gradlew build --no-daemon --stacktrace`.
