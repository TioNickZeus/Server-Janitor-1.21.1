# Changelog

All notable changes to **Server Janitor** will be documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/), and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [Unreleased]

### Added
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
