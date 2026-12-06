# AGENT.md — AI Agent & Developer Operating Manual

> **Scope**: Operating standards, architectural invariants, Git Flow, and surgical editing discipline for **Server Janitor** (`serverjanitor`).  
> **Repository**: `TioNickZeus/Server-Janitor-1.21.1` • **Loader**: NeoForge `1.21.1` • **Java**: `21` (`Temurin`)  
> **Authoritative Specs**: Read [`ARCHITECTURE.md`](ARCHITECTURE.md) and [`IMPLEMENTATION_PLAN.md`](IMPLEMENTATION_PLAN.md) before modifying code.

---

## 1. Core Mission & Architectural Invariants

Every AI agent and contributor working in this repository **must strictly preserve** these 10 invariants (matching [`ARCHITECTURE.md`](ARCHITECTURE.md) §4):

1. **100% Server-Side Execution & Vanilla Client Compatibility**:
   - Unmodified vanilla (and modpack) clients without Server Janitor installed **must always** be able to join.
   - Never add `client/` packages, `Dist.CLIENT`, client screens/renderers/keybindings, custom `CustomPacketPayload`s, or synced registries (blocks, items, creative tabs, entities).
   - Deliver UX strictly through vanilla mechanics: `sendSystemMessage`, Action Bar (`displayClientMessage(..., true)`), `ClickEvent` / `HoverEvent`, `playNotifySound`, and vanilla `ChestMenu` (`SimpleMenuProvider`).
2. **Zero-Mixin Policy (v1)**:
   - Do not add Mixin configs (`[[mixins]]`) or mixin classes in v1. Use NeoForge events and native server APIs (`MinecraftServer`, `ServerLevel`, `Capabilities`).
3. **No Static Runtime Singletons / No World State Leaks**:
   - Never store mutable server/world/timer state in `static` fields or `INSTANCE` singletons.
   - All runtime services and ephemeral buffers (`CleanupTrashVault`, schedulers, cooldowns, escalation state) belong inside `ServerJanitorRuntime` scoped per `MinecraftServer`.
4. **Zero Server Crash Policy**:
   - No exception from any scheduler, listener, or lang/config reader may crash the server tick thread.
   - Wrap tick loops and event handlers in `SafeExecution` (with rate-limited logging).
   - Guard config accesses outside active gameplay with `JanitorConfig.SPEC.isLoaded()` / `ConfigSnapshot.DEFAULTS`.
5. **Zero Heavy Tick Work**:
   - Never call `ModConfigSpec.ConfigValue#get()` or parse resource strings inside tick loops; read pre-compiled `ConfigSnapshot`.
   - Never scan all entities every tick; run scans on spaced intervals (`scanIntervalSeconds`) and use `ServerLevel#getEntities(...)` (which only visits loaded chunks and never forces chunk loading).
6. **Monotonic Timing (`TimeSource` / `Util.getMillis()`)**:
   - All cleanup intervals, countdowns, cooldowns, and escalation timers must use injected `TimeSource` (backed by `Util.getMillis()` in production), clamping single-tick deltas so Singleplayer pauses do not trigger timer bursts.
7. **Inviolable Entity & Item Protections**:
   - Automatic cleanups (including Strategy B chunk cap) must never remove: `Player`, `#c:bosses`, entities with `hasCustomName()`, tamed animals (`TamableAnimal#isTame()`), player vehicles/passengers, entities matching `neverRemoveEntities`, or `ItemEntity`s with `age < 0` (immortal/display items).
8. **Server-Side Localization & Key Parity**:
   - Never ship hardcoded player-facing strings or raw unbundled `Component.translatable` keys to vanilla clients.
   - Every key in `src/main/resources/assets/serverjanitor/lang/en_us.json` must exist in `pt_br.json` with non-blank text and identical `{placeholder}` tokens.
9. **Additive & Backward-Compatible Design**:
   - Preserve existing TOML config keys, defaults, and `/janitor` command contracts across minor updates.
10. **Anti-Drift Documentation Discipline**:
    - Keep `ARCHITECTURE.md` status tags (`[Wired]`/`[Partial]`/`[Planned]`), `KNOWN_ISSUES.md`, `CHANGELOG.md`, and config comments in sync with code in the same commit/PR.

---

## 2. Git Flow & Commit Standards

Never commit directly to `main` once feature branches are active; branch off `origin/main` when working via PRs.

- **Branch prefixes**: `feat/`, `fix/`, `chore/`, `docs/`, `perf/`, `test/`.
- **Conventional Commits**:
  ```text
  <type>(<scope>): <imperative summary in present tense>

  - Why and what changed
  - Affected config keys or invariants (if any)
  ```
  Allowed types: `feat`, `fix`, `docs`, `refactor`, `perf`, `chore`, `test`.

---

## 3. Pre-PR Verification Checklist

Before finalizing any change or opening a PR:

- [ ] **Compile clean**: `./gradlew compileJava --no-daemon` exits 0 with **zero** `-Xlint:all` warnings (no unused imports, raw types, or unchecked warnings).
- [ ] **Automated tests & guardrails**: `./gradlew test --no-daemon` passes (`SideSafetyGuardrailTest`, `TranslationParityGuardrailTest`, and unit/FML tests).
- [ ] **Full build**: `./gradlew build --no-daemon --stacktrace` passes cleanly.
- [ ] **Server-side & zero-mixin check**: No client imports, no synced registries, no Mixins.
- [ ] **Reconciliation**: If a bug was fixed or config/public behavior changed, update `KNOWN_ISSUES.md`, `ARCHITECTURE.md`, `CHANGELOG.md`, `README.md`, and config comments in the same change.

---

## 4. Surgical Editing & Anti-Rewrite Policy

Treat functional code as **load-bearing until proven otherwise**:
1. **Minimal Diff Principle**: Touch only lines strictly needed for the task; avoid drive-by reformatting or unrelated renames.
2. **No Drive-By Refactors**: Log unrelated smells in `KNOWN_ISSUES.md` or improvements in `ROADMAP.md` instead of mixing refactors into a feature/fix diff.
3. **Read Before You Write**: Always read the target methods and call sites before editing.
4. **One Concern Per Change**: Keep each commit/PR focused on a single phase, feature, or fix.
5. **Ask When Ambiguous**: Never invent silent behavioral assumptions when requirements or defaults are unclear; check [`IMPLEMENTATION_PLAN.md`](IMPLEMENTATION_PLAN.md) or ask the maintainer.

---

## 5. Exploit & Edge-Case Triage (`KNOWN_ISSUES.md`)

- Consciously accepted v1 trade-offs are tracked in [`KNOWN_ISSUES.md`](KNOWN_ISSUES.md) under `[Accepted Trade-Off]`.
- Unverified edge cases or modpack interactions go under `[Pending Testing]` with step-by-step reproduction notes before jumping to speculative workarounds.

---

## 6. Key File Index

| File | Purpose | Maintenance Rule |
| :--- | :--- | :--- |
| [`IMPLEMENTATION_PLAN.md`](IMPLEMENTATION_PLAN.md) | Self-contained technical spec & phased plan | Consult before implementing Phases 1–4 or v2.0. |
| [`ARCHITECTURE.md`](ARCHITECTURE.md) | SSOT for structure, tags, and invariants | Update `[Wired]`/`[Partial]`/`[Planned]` tags as phases land. |
| [`ROADMAP.md`](ROADMAP.md) | Delivery milestones & backlog | Mark completed phases/items; keep future scope out of v1 diffs. |
| [`KNOWN_ISSUES.md`](KNOWN_ISSUES.md) | Edge-case triage & accepted trade-offs | Reconcile status when fixing or testing edge cases. |
| [`CHANGELOG.md`](CHANGELOG.md) | Release and `[Unreleased]` notes | Record every user-facing or architectural change. |
| [`README.md`](README.md) | Public overview, commands, build instructions | Update when commands, requirements, or behavior change. |
| [`build.gradle`](build.gradle) | ModDevGradle, `-Xlint:all`, JUnit 5, `unitTest` | Keep configuration-cache compatible. |
| [`gradle.properties`](gradle.properties) | Versions, `mod_id`, `mod_group_id`, `mod_license` | Update `mod_version` on release prep. |
