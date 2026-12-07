# Changelog

All notable changes to **Server Janitor** will be documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/), and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [Unreleased]

### Added
- **Phase 4 — Villager Limit, Commands & Hardening**:
  - `VillagerLimitService` & `VillagerLimitEventHandler`: opt-in prevent-only villager density limiter (`enabled = false` by default) supporting spherical `RADIUS` and `CHUNK` modes, natural worldgen (`CHUNK_GENERATION` / `STRUCTURE`) exemption, `loadedFromDisk()` guard, dimension-travel (`EntityTravelToDimensionEvent`) exemption, `LivingConversionEvent.Pre` retry timer backoff (`200` ticks), breeding deferral from `FinalizeSpawnEvent` to positioned `EntityJoinLevelEvent`, and throttled nearby-player Action Bar notifications.
  - `JanitorCommand`: full Brigadier `/janitor` command tree with public `/janitor next` (`level >= 0`) and OP-restricted (`level >= 2`) `status`, `inspect`, `clean items [all|dominant]`, `clean entities`, `clean chunk <dim> <cx> <cz> [entity_type]`, `trash`, `protect add|remove|list`, `tp`, `ack`, and `reload` subcommands.
  - Wired `VillagerLimitService` into `ServerJanitorRuntime` and registered villager event listeners and `RegisterCommandsEvent` in `ServerJanitor`.
  - Completed `en_us.json` and `pt_br.json` localization keys for villager limit notices and all `/janitor` command outputs/errors, plus `VillagerLimitServiceTest`, `JanitorCommandTest`, and expanded `ServerJanitorRuntimeTest`.
- **Phase 3 — Entity Cleanup, Lag Monitor & Strategy B Escalation**:
  - `EntityCleanupService`: periodic and on-demand cleanup over the 17-mob default whitelist (excluding `zombie_villager` and `ghast`), manual chunk cleanup (`/janitor clean chunk` backend), Strategy B same-type per-chunk cap (`100 -> 30` oldest entities), and strict inviolable protections (`Player`, `ItemEntity`, `#c:bosses`, custom names, tamed animals/horses, player vehicles/passengers, `neverRemoveEntities`, and `PersistenceRequired`).
  - `LagMonitorService`: spaced hotspot scans (`scanIntervalSeconds`) reading native `MinecraftServer#getAverageTickTimeNanos()`, counting `ItemEntity` stacks, and aggregating all loaded non-player entities by `(Dimension, ChunkPos)` and `EntityType` without forcing chunk loads.
  - `StaffAlertService`: OP (`level >= 2`) hotspot and emergency escalation alerts with clickable `[Teleport]` (`RUN_COMMAND`) and `[Clean Chunk]` (`SUGGEST_COMMAND`) components, localized tooltips, and per-chunk/global cooldowns.
  - `EmergencyCoordinator`: sustained MSPT and item-overload state machine (`NORMAL` -> selective dominant cleanup -> `PENDING_FALLBACK` -> `STAFF_ACKNOWLEDGED` / 60s Strategy B fallback -> `COOLDOWN` / exponential `ANTI_LOOP_BACKOFF`), wired into `ServerJanitorRuntime` under `SafeExecution`.
  - Added `MessageService` `Component`-based clickable button overloads, 11 new `en_us.json` / `pt_br.json` localization keys, `EntityCleanupServiceTest`, `LagMonitorServiceTest`, `StaffAlertServiceTest`, `EmergencyCoordinatorTest`, and expanded `MessageServiceTest` and `ServerJanitorRuntimeTest`.
- **Phase 2 — Item Cleanup, Protection & Trash Vault**:
  - `CleanupTrashVault`: ephemeral 54-slot RAM container (`SimpleContainer`) scoped per `ServerJanitorRuntime`, atomic stack merging/replacement, `trashIgnoredItems` filtering, clean 54-slot overflow handling, and vanilla 6-row `ChestMenu` (`SimpleMenuProvider`) for OPs (`level >= 2`).
  - `ItemCleanupService`: monotonic real-time countdown scheduler with clamped tick deltas and warning broadcasts, `minItemAgeSeconds` and `age < 0` immortal/display item immunity, `protectedItems` (`ResourceMatcher`), custom name / enchanted (including `STORED_ENCHANTMENTS`) / non-empty container & bundle protections, selective dominant item cleanup (`findDominantKeys`), and `ignoredDimensions` support.
  - Wired `CleanupTrashVault` and `ItemCleanupService` into `ServerJanitorRuntime` tick, config reload, and shutdown cleanup lifecycles, plus `serverjanitor.trash.title` localization in `en_us.json` and `pt_br.json`.
  - Added `CleanupTrashVaultTest`, `ItemCleanupServiceTest`, and expanded `ServerJanitorRuntimeTest`.
- **Phase 1 — Core Foundations**:
  - `TimeSource` injectable monotonic clock (`Util::getMillis`) with single-tick delta clamping and `SafeExecution` instance-scoped exception guard with rate-limited logging.
  - `ResourceMatcher<T>` pre-compiled matcher supporting exact IDs, `modid:*` wildcards, and `#tag` (including NeoForge `c:` common tags).
  - `JanitorConfig` (`ModConfig.Type.COMMON` at `config/serverjanitor-common.toml`), immutable `ConfigSnapshot` published on `ModConfigEvent`, `ConfigSnapshot.DEFAULTS` fallback, and safe `protectedItems` mutation helpers.
  - `LangRepository` (auto-extracts `en_us.json` / `pt_br.json` without overwriting admin edits, merges overrides over bundled defaults) and `MessageService` (`&` legacy colors, literal `{placeholder}` substitution, clickable `ClickEvent`/`HoverEvent` components, chat/action bar/OP alert delivery).
  - `ServerJanitorRuntime` and `ServerLifecycleHandler` scoped per `MinecraftServer` lifecycle without static runtime singletons.
  - Unit and FML config test suites (`TimeSourceTest`, `SafeExecutionTest`, `ResourceMatcherTest`, `ConfigSnapshotTest`, `JanitorConfigSpecTest`, `LangRepositoryTest`, `MessageServiceTest`, `ServerJanitorRuntimeTest`).
- Standalone technical specification in `IMPLEMENTATION_PLAN.md` covering v1.0 Phases 0–4 and v2.0 container break protection readiness.
- Clean 100% server-side, zero-mixin `ServerJanitor` entrypoint (`com.tio.serverjanitor.ServerJanitor`).
- Starter localization resources in `assets/serverjanitor/lang/en_us.json` and `pt_br.json`.
- Governance documentation suite (`ARCHITECTURE.md`, `AGENT.md`, `ROADMAP.md`, `KNOWN_ISSUES.md`, `CHANGELOG.md`, `README.md`).
- Automated JUnit 5 architectural guardrails:
  - `SideSafetyGuardrailTest` (enforces zero client-side imports/markers and zero active Mixin configs in `neoforge.mods.toml`).
  - `TranslationParityGuardrailTest` (enforces key-set parity, non-blank values, and `{placeholder}` parity across `en_us.json` and `pt_br.json`).

### Changed
- Configured `gradle.properties` (`mod_license=CC-BY-NC-4.0`, `mod_group_id=com.tio.serverjanitor`, `neo_version=21.1.265`) and `neoforge.mods.toml`.
- Configured `build.gradle` with `-Xlint:all`, JUnit Jupiter `5.10.2`, `neoForge.unitTest`, and configuration-cache-safe test properties.

### Removed
- Template NeoForge example mod boilerplate (`com.example.examplemod`, `ServerJanitorClient.java`, example block/item/creative tab/config).
