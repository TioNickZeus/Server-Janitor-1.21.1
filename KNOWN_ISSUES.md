# KNOWN_ISSUES.md — Server Janitor

> Triage board for consciously accepted architectural trade-offs, modpack compatibility boundaries, and edge cases awaiting in-game verification.  
> Status tags: `[Accepted Trade-Off]`, `[Pending Testing]`, `[Confirmed]`, `[Resolved]`.

---

## 1. Consciously Accepted v1 Trade-Offs (`[Accepted Trade-Off]`)

1. **Single-Entity AI Lag Is Not Detected Individually (Zero-Mixin Policy)** `[Accepted Trade-Off]`
   - **Context**: In v1, Server Janitor runs 100% zero-mixin and detects entity lag by chunk/type density correlated with native server MSPT.
   - **Limitation**: A single isolated mob stuck in a broken modded AI pathfinding loop (1 entity consuming 30 ms/tick) will not appear as a high-count chunk hotspot.
   - **Mitigation**: Dedicated profilers (e.g., Spark) remain compatible alongside Server Janitor thanks to zero-mixin design.

2. **Villager Limit Uses Prevent-Only Enforcement (Transport Bypass Possible)** `[Accepted Trade-Off]`
   - **Context**: When enabled, `VillagerLimitEventHandler` blocks breeding, zombie villager curing, and excess new spawns above the configured limit.
   - **Limitation**: Players pushing already-existing villagers from outside the radius/chunk via boats, minecarts, or Nether portals can exceed the local cap without being blocked or auto-killed.
   - **Rationale**: Never silently killing existing villagers avoids accidental loss of high-value traded villagers; `LagMonitorService` still surfaces dense chunks in staff alerts if they cause lag.

3. **Un-tagged Modded Bosses Without `#c:bosses` or Custom Name** `[Accepted Trade-Off]`
   - **Context**: Automatic cleanups protect `#c:bosses`, `hasCustomName()`, tamed animals, player vehicles/passengers, and `neverRemoveEntities`.
   - **Limitation**: A modded boss that omits both the `#c:bosses` entity type tag and a custom name could be subject to Strategy B's extreme chunk cap (`> 100` of the same type in one chunk, though bosses rarely spawn at 100+ per chunk) or manual chunk wipes.
   - **Mitigation**: Admins can add any entity ID, `modid:*`, or `#tag` to `entity_cleanup.neverRemoveEntities` in `config/serverjanitor-common.toml`.

4. **Emergency Selective Cleanup When 500+ Ground Items Have No Dominant Type** `[Accepted Trade-Off]`
   - **Context**: Selective emergency cleanup only removes dominant item types (`>= dominantMinEntities` or `>= dominantMinSharePercent`) to avoid blindly deleting varied player drops.
   - **Limitation**: Breaking several full storage chests of hundreds of distinct item types will not be cleaned immediately by the selective pass.
   - **Mitigation**: `EmergencyCoordinator` immediately alerts online OPs (`level >= 2`) and escalates to the 60s fallback (saving non-ignored items to the 54-slot Trash Vault) if MSPT stays critical and no OP responds.

---

## 2. Edge Cases Queued for In-Game Verification (`[Pending Testing]`)

1. **Singleplayer Pause Clock Delta Clamping** `[Pending Testing]`
   - **Goal**: Verify in Phase 2/4 that pausing Singleplayer for 10+ minutes does not cause `ItemCleanupService` countdown warnings or `EmergencyCoordinator` timers to fire all at once upon unpausing.
2. **Immortal / Display `ItemEntity` Detection Across Mods** `[Pending Testing]`
   - **Goal**: Confirm that skipping `itemEntity.getAge() < 0` (such as `Short.MIN_VALUE`) cleanly preserves showcase/pedestal/modded display items without false removals.
3. **Dedicated Server + Vanilla Client End-to-End Smoke Test (Phase 4)** `[Pending Testing]`
   - **Goal**: Start `runServer`, connect with an unmodified vanilla `1.21.1` client, and verify `/janitor next`, `/janitor status`, `/janitor inspect` clickable buttons, `/janitor trash` chest UI, `/janitor protect add|remove|list`, `/janitor tp`, `/janitor ack`, `/janitor reload`, and `villager_limit` breeding/curing/portal transfer behavior in-game.
