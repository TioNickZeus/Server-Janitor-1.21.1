# ROADMAP.md — Server Janitor

> Tracked delivery plan from Phase 0 scaffolding through v1.0 and v2.0.  
> Full technical specifications live in [`IMPLEMENTATION_PLAN.md`](IMPLEMENTATION_PLAN.md).

---

## Phase 0 — Scaffolding, Governance & Guardrails (`[Done]`)
- [x] Author self-contained [`IMPLEMENTATION_PLAN.md`](IMPLEMENTATION_PLAN.md)
- [x] Remove template boilerplate (`com.example.examplemod`, client entrypoint, example registries)
- [x] Create minimal 100% server-side entrypoint (`ServerJanitor.java`)
- [x] Configure `gradle.properties`, `neoforge.mods.toml`, and `build.gradle` (`-Xlint:all`, JUnit 5, `neoForge.unitTest`)
- [x] Create base `en_us.json` and `pt_br.json` language resources
- [x] Establish 6 living governance documents (`ARCHITECTURE.md`, `AGENT.md`, `ROADMAP.md`, `KNOWN_ISSUES.md`, `CHANGELOG.md`, `README.md`)
- [x] Add automated `SideSafetyGuardrailTest` and `TranslationParityGuardrailTest`

## Phase 1 — Core Foundations (`[Done]`)
- [x] `TimeSource`, `SafeExecution` (with rate-limited logging)
- [x] `ResourceMatcher<T>` (`id`, `modid:*`, `#tag`) + unit tests
- [x] `JanitorConfig` (`COMMON` TOML) + `ConfigSnapshot` immutable `volatile` record + FML config tests
- [x] `LangRepository` (`config/serverjanitor/lang/*.json` auto-extraction & safe merge) + `MessageService` (`&` colors, placeholders, clickable components)
- [x] `ServerJanitorRuntime` & `ServerLifecycleHandler` (per-server lifecycle, zero static state leaks)

## Phase 2 — Item Cleanup, Protection & Trash Vault (`[Done]`)
- [x] `ItemCleanupService` (monotonic countdown warnings, `minItemAgeSeconds`, `age < 0` immortal protection, `protectedItems`, custom name/enchanted/non-empty container rules)
- [x] `CleanupTrashVault` (54-slot ephemeral RAM container, `trashIgnoredItems` filtering, vanilla `ChestMenu.sixRows` for OPs)
- [x] Unit tests for protection rules, countdown scheduling, and trash vault overflow/filtering

## Phase 3 — Entity Cleanup, Lag Monitor & Strategy B Escalation (`[Done]`)
- [x] `EntityCleanupService` (17-mob default vanilla whitelist, inviolable protection rules, per-chunk cleanup)
- [x] `LagMonitorService` (native MSPT reading, `ItemEntity` stack counter, all-entity `(Dimension, ChunkPos)` + `EntityType` hotspot scanner)
- [x] `StaffAlertService` (OP `level >= 2` alerts with clickable `[Teleport]` `RUN_COMMAND` and `[Clean Chunk]` `SUGGEST_COMMAND`)
- [x] `EmergencyCoordinator` (selective dominant-item cleanup -> OP alert -> 60s Strategy B fallback with `staffAck`, optional chunk cap `100 -> 30`, and anti-loop backoff)
- [x] Comprehensive state-machine unit tests with fake `TimeSource`

## Phase 4 — Villager Limit, Commands & Hardening (`v1.0` — `[Partial: In-Game Manual Verification Pending]`)
- [x] `VillagerLimitService` & `VillagerLimitEventHandler` (Prevent-Only, opt-in `enabled = false`, `RADIUS` 20/32 blocks & `CHUNK` modes, `loadedFromDisk()`, dimension-travel exemption, & natural worldgen guards)
- [x] Full `/janitor` Brigadier command tree (`next`, `status`, `inspect`, `clean`, `trash`, `protect add|remove|list`, `tp`, `ack`, `reload`)
- [x] Complete `en_us.json` and `pt_br.json` translations
- [x] Unit & Brigadier command tests (`VillagerLimitServiceTest`, `JanitorCommandTest`, expanded `ServerJanitorRuntimeTest`) & `ARCHITECTURE.md` status reconciliation
- [ ] Dedicated server (`runServer`) + Singleplayer/vanilla client live in-game verification (tracked in [`KNOWN_ISSUES.md`](KNOWN_ISSUES.md))

---

## Future Milestones (`v2.0+`)
- [ ] **v2.0 — High-Capacity Container Break Protection (`container/`, `compat/`)**:
  - Intercept `BlockEvent.BreakEvent` on containers (`Capabilities.ItemHandler.BLOCK` + `Container` fallback).
  - Short-circuit entity-drop estimation (`ceil(count / maxStackSize)`) to prevent breaking storage blocks (e.g., *Sophisticated Storage* chests/barrels) that would explode thousands of `ItemEntity`s onto the ground.
  - Exempt tag/block list (`#minecraft:shulker_boxes`, `ender_chest`) and optional isolated `compat/sophisticatedstorage/` integration.
- [ ] **Optional Post-v1 Enhancements (only if production metrics justify)**:
  - On-demand profiling diagnostics or `/janitor` summary reports for long-running servers.
