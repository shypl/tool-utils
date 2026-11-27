# AGENTS.md

## Build & test

Gradle wrapper, Kotlin/JVM toolchain 25, run from the repo root.

- Single test class / method: `./gradlew test --tests "org.shypl.tool.utils.TestCoreUtils"` / `--tests "org.shypl.tool.utils.TestCoreUtils.testSluice"`
- Local snapshot publish: `./gradlew publishToMavenLocal -Prelease.scope=patch -Prelease.stage=SNAPSHOT`
- Release (nebula.release): `./gradlew final -Prelease.scope=<patch|minor|major>`; remote publishing needs `-PshyplMavenUrl=... -PshyplMavenUsername=... -PshyplMavenPassword=...`. Don't run release tasks unless explicitly asked.

Snapshot dependencies `org.shypl.tool:tool-lang` and `org.shypl.tool:tool-logging` come from `nexus.capjack.ru` or `mavenLocal`; a build failing on missing `org.shypl.tool.lang.*` / `org.shypl.tool.logging.*` symbols means those snapshots are out of sync.

## Architecture

Layers build on each other bottom-up, so changes near the bottom propagate widely. Detailed contracts live in KDoc (`Assistant`, `AbstractExecutorAssistant`, `Worker`, `LivingWorker`, `EventChannel`, `Keeper`, `StorageKeeper`, `ObjectPool`) — read it before changing a layer and keep it in sync.

- `Assistant` **never runs code inside the call**: `Worker` schedules each next task through it and would overflow the stack otherwise.
- `ErrorHandler` is the universal failure sink: use `catching({ message }) { … }` / `handleCaughtError` (inside your own `catch`) / `handleErrorFullSafety`, never raw `handleError`; none of them throws. Every `Throwable`, `VirtualMachineError` included, is reported and swallowed: no special handling of "fatal" errors by design, reacting to them is up to the application.
- `Composite*` / `Late*` lifecycle wrappers propagate target errors to the caller (`Composite*` via `forEachSafely`).
- `operation`: per-arity `Operation0..4` / `OperationAction0..4` / `OperationDepo0..4` over sealed bases whose `internal inline` helpers keep invocation free of lambda allocations; they propagate errors to the caller, not to `ErrorHandler`. `OperationDepo` is copy-on-write (lock-free `invoke`); its `onFill` / `onEmpty` are called under the depo lock (to keep them alternating) — the only callbacks here called under a lock.

## Pitfalls

- Executors passed to assistants must use `AbortPolicy` and never run tasks on the submitting thread. Assistants don't reconfigure the executor: the owner sets `removeOnCancelPolicy = true` (create `ScheduledThreadPoolExecutor` directly), otherwise rescheduling leaks canceled tasks.
- `ErrorHandler` is never called under the `Worker` lock; the assistant, `cancel` and `ErrorHandler` are never called under a `StorageKeeper` entry lock. Inside `Worker` / `Keeper` / event internals, callback errors go to `ErrorHandler` instead of being thrown — throwing there corrupts state.
- `Worker` deliberately doesn't check `assistant.stopped` on its hot path (a stopped assistant is an application error): a refused next step discards the queue and is reported; a next step dropped by `shutdownNow` leaves the worker working forever. Don't add such checks.
- `EventObservers` is never modified while delivering, so it has no snapshots or locks — keep it that way.
- `ArrayObjectPool.poll` / `offer` may spuriously report empty / full under contention — harmless, don't "fix" it with spinning. Pool errors are deliberately not routed to `ErrorHandler`.
- `pool.use { }` (element lease) vs `kotlin.io.use` (closes the pool): ours wins only when imported / in the same package.
- `HashBiMap.put` with a value owned by another key silently removes that key — intended.

## Testing notes

`kotlin("test")` (JUnit 4); concurrency tests must stay runnable by a plain `./gradlew test`. Keeper tests use `TestTimeSource` and a `TimedAssistant` that runs due tasks on `fireDue()`, and wait for keeper waiters by thread state (`TIMED_WAITING` = waiting inside the keeper; storage blocks use untimed waits) instead of `sleep`. `TestKeeperConcurrent` workers pause between steps (`pauseNanos`) — without pauses entities are never idle and timer flushes aren't exercised. Pool concurrency tests run with `tracking = true`.

## Conventions

- Tab indentation, 4-space tab width.
