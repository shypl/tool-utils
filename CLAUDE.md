# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## Build & test

Gradle wrapper, Kotlin/JVM toolchain 25. All commands are run from the repo root.

- Full build: `./gradlew build`
- Tests: `./gradlew test`
- Single test class / method: `./gradlew test --tests "org.shypl.tool.utils.TestCoreUtils"` / `--tests "org.shypl.tool.utils.TestCoreUtils.testSluice"`
- Local snapshot publish: `./gradlew publishToMavenLocal -Prelease.scope=patch -Prelease.stage=SNAPSHOT`
- Release (nebula.release): `./gradlew final -Prelease.scope=<patch|minor|major>`; remote publishing needs `-PshyplMavenUrl=... -PshyplMavenUsername=... -PshyplMavenPassword=...`. Don't run release tasks unless explicitly asked.

Snapshot dependencies `org.shypl.tool:tool-lang` and `org.shypl.tool:tool-logging` come from `nexus.capjack.ru` or `mavenLocal`; a build failing on missing `org.shypl.tool.lang.*` / `org.shypl.tool.logging.*` symbols means those snapshots are out of sync.

## Architecture

Kotlin/JVM utility library; layers build on each other bottom-up, so changes near the bottom propagate widely. Detailed contracts live in KDoc (`Assistant`, `AbstractExecutorAssistant`, `Worker`, `LivingWorker`, `EventChannel`, `Keeper`, `StorageKeeper`, `ObjectPool`) — read it before changing a layer and keep it in sync.

- Lifecycle: `Cancelable` / `Closeable` (typealias to `java.io.Closeable`, no-op is `Closeable_DUMMY`) / `Stoppable`, each with `Composite*` and `Late*`. These propagate target errors to the caller (`Composite*` via `forEachSafely`).
- `ErrorHandler` is the universal failure sink: use `catching({ message }) { … }` / `handleCaughtError` (inside your own `catch`) / `handleErrorFullSafety`, never raw `handleError`. A fatal error (`Throwable.fatal`) is reported once per thread (thread-local mark) and rethrown, so layers it passes through don't report it again. Handler-less helpers are in the companion: `ErrorHandler.protect(code, fail)`, `ErrorHandler.logErrorFullSafety`.
- Async stack: `Assistant` (deferred runner, **never runs code inside the call** — `Worker` relies on it and would stack-overflow otherwise) → `Worker` (one task at a time, inline re-entry on the working thread) → `LivingWorker` (`alive` flag filtering only `*OnLive` methods).
- `event/`: `DirectEventChannel` (not thread-safe) and `WorkerEventChannel` share `EventObservers`; all calls take effect strictly in call order, calls made during a delivery are queued after it.
- `keeper/`: `Keeper` entity cache with leases, `StorageKeeper` implementation over `Storage`.
- `pool/`: `ArrayObjectPool` (lock-free Vyukov MPMC ring), `collections/`, `Sluice`.

## Pitfalls

- Executors passed to assistants: must use `AbortPolicy` (discard / caller-runs policies are rejected or lose code), never a same-thread executor. Assistants don't reconfigure the executor — the owner sets `removeOnCancelPolicy = true` (`ScheduledThreadPoolExecutor` directly; `Executors.newSingleThreadScheduledExecutor()` can't be configured), otherwise rescheduling leaks canceled tasks.
- `ErrorHandler` is never called under the `Worker` lock (the handler may use the worker or wait for a thread that does); the assistant, `cancel` and `ErrorHandler` are never called under a `StorageKeeper` entry lock. Inside `Worker` / `Keeper` / event internals, callback errors go to `ErrorHandler` instead of being thrown — throwing there corrupts state.
- A stopped assistant has no special state in `Worker`: a refused next step discards the queue and is reported; it is noticed only when a task is queued.
- `EventObservers` is never modified while delivering, so it has no snapshots or locks — keep it that way.
- `Storage` must not access its keeper (no recursion detection).
- `ArrayObjectPool.poll` / `offer` may spuriously report empty / full under contention — harmless, don't "fix" it with spinning. Pool errors are deliberately not routed to `ErrorHandler`.
- `pool.use { }` (element lease) vs `kotlin.io.use` (closes the pool): ours wins only when imported / in the same package.
- `KeyedSet` membership is by key, `equals` / `hashCode` by elements.

## Testing notes

`kotlin("test")` on JUnit Platform; concurrency tests must stay runnable by a plain `./gradlew test`. Keeper tests use `TestTimeSource` and a `TimedAssistant` that runs due tasks on `fireDue()`, and wait for keeper waiters by thread state (`TIMED_WAITING` = waiting inside the keeper; storage blocks use untimed waits) instead of `sleep`. `TestKeeperConcurrent` workers pause between steps (`pauseNanos`) — without pauses entities are never idle and timer flushes aren't exercised. Pool concurrency tests run with `tracking = true`. In tests use `ScheduledThreadPoolExecutor` directly.

## Conventions

- Tab indentation, 4-space tab width.
