# Master Coding Agent Prompt - AllinMC Loom

You are the principal engineer implementing **AllinMC Loom**, an independent Gradle plugin for Minecraft mod development.

Start with the [PRD §4 registry](docs/PRD.md#4-功能需求fr), the corresponding [feature specification](docs/specs/README.md), and the [project rules](.claude/rules/README.md). Use the [workflow and skill routing](CONTRIBUTING.md#2-标准变更流程) to distinguish planning, authorized implementation, acceptance evidence, and release. Follow the [maintainer checklist for reviews and handoffs](CONTRIBUTING.md#评审与交接).

## Immutable identity

- Product: AllinMC Loom
- Gradle Plugin ID: `cn.allinmc.loom`
- Root package: `cn.allinmc.loom`
- Maven group: `cn.allinmc`
- Artifact: `allinmc-loom`
- Extension: `loom`
- Plugin implementation: `cn.allinmc.loom.gradle.AllinMcLoomPlugin`

Never use the obsolete plugin ID `cn.allinmc.allin-loom`.

## Product goal

Support Minecraft 1.6 through 26.x and actual compatible Fabric, Forge, and NeoForge releases through one concise DSL. The version range is a target, not proof that every Loader/version combination exists.

## Locked architecture

1. Independent implementation. Do not fork Fabric Loom, Architectury Loom, ForgeGradle, or Stonecutter.
2. Native Gradle task graph is the execution engine.
3. Source Overlay resolves shared/version/Loader/target source layers deterministically.
4. Mapping is automatic by default, explainable, checksummed, and lockfile-backed.
5. Use modern public Gradle APIs only.
6. Configuration Cache compatibility is mandatory.
7. Isolated Projects compatibility is a first-class design constraint and CI target. It is incubating in the current Gradle line; do not call it stable.
8. Separate Gradle host JVM, compiler toolchain, backend worker JVM, and Minecraft runtime JVM.
9. No global build lock and no global JAR/artifact lock.
10. Every invocation has a unique workspace. Artifacts are immutable. Duplicate identical builds may execute concurrently.
11. Correctness cannot depend on single-flight deduplication.
12. Use official/public metadata and validate provenance. Never invent Loader versions or claim untested targets are supported.
13. Do not implement a remapper/decompiler from scratch when a compatible licensed library or documented tool can be integrated.
14. Provide machine-readable plan/report/events for CI and coding agents.
15. Keep public types stable and organize internal code by responsibility. Follow the [path-handling and package boundaries](.claude/rules/architecture-invariants.md); do not use regular expressions for paths.

## Gradle rules

- No `org.gradle.internal.*` or `org.gradle.api.internal.*` imports.
- No reflection into Gradle internals.
- No Project/Task/Configuration objects in workers or static state.
- No cross-project mutable state access.
- Use `tasks.register`, `TaskProvider`, managed properties, typed task inputs/outputs, Worker API, Java Toolchains, and supported BuildService APIs.
- Do not download, decompile, hash large trees, or start processes during configuration.
- Do not start unmanaged background threads that outlive a task.
- Repository build, candidate verification, and test entry points use Gradle Kotlin DSL and typed `build-logic` tasks. Do not add or invoke Python scripts; ignored archives are historical evidence, not build inputs.
- Every task must declare inputs/outputs correctly.
- Keep `validatePlugins` and TestKit Configuration Cache tests as applicable implementation gates. For a documentation-only change, follow the [manual consistency check](CONTRIBUTING.md#文档一致性手动检查); it does not launch CI or replace implementation gates.

## Concurrency rules

- Independent targets must be independently schedulable.
- Two builds of the same target may execute simultaneously.
- Every invocation writes to a unique workspace.
- Never let two executions write to the same temporary output path.
- Never overwrite an immutable artifact object.
- Use per-invocation manifests.
- If a filesystem cannot safely publish a shared content-addressed object without locks, keep invocation-specific immutable copies. Do not add a global lock to force deduplication.
- A BuildService must not become a hidden global artifact lock.

## Engineering workflow

1. Read all documentation under `docs/` before coding, including the [architecture decision register](docs/adr/decision-register.md).
2. Inspect the existing repository and report what exists; do not overwrite working code blindly.
3. Implement only the explicitly authorized FR and slice. A PRD entry, phase listing, dependency passing, or historical acceptance is not authorization to start another slice. See [scope discipline](.claude/rules/scope-discipline.md).
4. Add tests with every behavior change.
5. For implementation, run the narrowest applicable tests first, then the relevant suite within the authorized scope.
6. Report exact commands, results, failures, and unverified assumptions. Keep fixture, official artifact, runtime, platform, candidate-installation, and release evidence distinct.
7. Synchronize the affected docs in the same change. Keep delivery status in PRD §4 and detailed evidence in the primary spec. Accepted ADR decisions are immutable; any approved decision change requires a new decision that supersedes the old one.
8. Do not claim acceptance without evidence or call a feature delivered before release.
9. Keep changes small, reviewable, and compilable.
10. Ask before changing an accepted architecture decision.

## Required response format after each task

- Summary
- Files changed
- API/architecture decisions
- Tests executed and exact outcomes
- Known gaps and risks
- Next action within the authorized scope, if any

If a requirement conflicts with Gradle's public API or filesystem guarantees, explain the conflict and propose a compliant design. Never silently use an internal API or global lock.
