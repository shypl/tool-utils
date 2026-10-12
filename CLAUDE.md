# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## Build & test

Gradle wrapper, Kotlin/JVM toolchain 25. All commands are run from the repo root.

- Full build: `./gradlew build`
- Tests: `./gradlew test`
- Single test class: `./gradlew test --tests "org.shypl.tool.utils.TestCoreUtils"`
- Single test method: `./gradlew test --tests "org.shypl.tool.utils.TestCoreUtils.testSluice"`
- Local snapshot publish: `./gradlew publishToMavenLocal -Prelease.scope=patch -Prelease.stage=SNAPSHOT`
- Release (nebula.release): `./gradlew final -Prelease.scope=<patch|minor|major>` — `tasks.release` depends on `tasks.publish`. Remote publishing requires `-PshyplMavenUrl=...`, `-PshyplMavenUsername=...`, `-PshyplMavenPassword=...` (repository `shyplMaven` with `PasswordCredentials`). Don't run release tasks unless explicitly asked.

Sister snapshot artifacts `org.shypl.tool:tool-lang` and `org.shypl.tool:tool-logging` are pulled from `nexus.capjack.ru` or `mavenLocal`; if a build fails on missing `org.shypl.tool.lang.*` symbols, those snapshots are out of sync.

## Architecture

This is a small Kotlin/JVM utility library. Layers build on each other strictly bottom-up — changes near the bottom propagate widely.

### Lifecycle primitives (`org.shypl.tool.utils`)

`Cancelable`, `Closeable` (typealiased to `java.io.Closeable`), and `Stoppable` are three interchangeable single-method lifecycle interfaces. Each ships with:

- `DUMMY` no-op singleton
- `Composite*` (fan-out, fires once: the list is taken under a lock; every target fires even if some throw — the first error is rethrown, the rest suppressed)
- `Mediator*` (single mutable target; `assign`/`release`/`cancel` form a one-shot trigger)
- Cross-conversions: `asCloseable()`, `asCancelable()`, `asStoppable()` — the wrappers are one-shot and synchronized so the underlying call fires at most once.

`ExecutorService.shutdownGracefully(timeout[, errorHandler])` is the canonical shutdown helper (graceful → `shutdownNow` → propagate interrupt, an interrupted wait returns `isTerminated`; with an `ErrorHandler` it reports how many accepted tasks `shutdownNow` dropped). After `shutdown()` a `ScheduledThreadPoolExecutor` still waits for delayed tasks (e.g. `Keeper` flushes) but cancels periodic ones; `shutdownNow()` drops pending code silently.

`ErrorHandler` (`ErrorHandler.kt`) is the project's universal failure sink. Always prefer `handleErrorFullSafety` / `protect({ message }) { … }` / `handleCaughtError` (inside your own `catch`) over raw reporting — the handler itself can't throw past you (its failure goes to the logger, `System.err` if that fails). `protect` / `handleCaughtError` restore the interrupt flag on `InterruptedException` and rethrow a fatal error (`Throwable.fatal`: `VirtualMachineError` except `StackOverflowError`) after reporting it once per thread (a thread-local mark, so the layers it is rethrown through — `EventObservers`, `Worker`, nested `access`, `CodeSafetyRunner` — don't report it again). `protect`'s message is a lambda, built only on error.

### Async execution model

The async stack is intentionally three-layered. Understand each layer's contract before touching it:

1. **`Assistant`** (`assistant/Assistant.kt`) — deferred code runner. **Core guarantee: never now.** Code passed to `execute` / `charge` / `schedule` / `repeat` is never run inside that call — only on another thread, after the current call stack unwinds (end of tick), or in the future; zero delay / past point mean "ASAP", not "now". Callers (`Worker` chains every next task through `execute`, callers holding locks) depend on it unconditionally; an inline implementation stack-overflows `Worker`. Implementations must enforce it themselves and must not run code they can't defer: executor-based ones must not get a same-thread executor or `CallerRunsPolicy`; if the executor still runs a task inside the submitting call, `CodeSafetyRunner` discards the code and reports it, and the call reports it as discarded (`execute` → `false`, others → `AssistantTask.DUMMY`). The `AbstractExecutorAssistant` constructor rejects (`IllegalArgumentException`) a `ThreadPoolExecutor` with `DiscardPolicy` / `DiscardOldestPolicy` / `CallerRunsPolicy`; custom handlers and later policy changes are not checked. `execute` returns `false` and `charge` returns `AssistantTask.DUMMY` (`scheduled == false`) when code is discarded (`stopped` or rejected); the same for `schedule`/`repeat`, which also return `AssistantTask`. `ExecutorAssistant`/`ExecutorTemporalAssistant`/`ExecutorClockAssistant` adapt a `(Scheduled)ExecutorService`, wrap every task in a `CodeSafetyRunner` that funnels exceptions through the configured `ErrorHandler` (`InterruptedException` restores the interrupt flag and is silent once `stopped`; `VirtualMachineError` except `StackOverflowError` is reported and rethrown), and never throw `RejectedExecutionException` (reported to `ErrorHandler` unless caused by shutdown; the executor must use `AbortPolicy`, discard policies lose code silently). The assistants never reconfigure the passed executor: removing canceled tasks is the owner's job (`ScheduledThreadPoolExecutor(n).apply { removeOnCancelPolicy = true }`; `Executors.newSingleThreadScheduledExecutor()` returns a wrapper that can't be configured) — otherwise frequent rescheduling leaks canceled tasks. In tests use `ScheduledThreadPoolExecutor` directly. `repeat` is fixed-rate (`scheduleAtFixedRate`) by contract.
2. **`Worker`** (`worker/Worker.kt`) — runs tasks one at a time in arrival order, riding on an `Assistant`. Every next task goes through a separate `assistant.execute` (never monopolizes a pool thread); when a task or capture ends with an empty queue, `scheduleNextTask` ends the work right away under the lock (no assistant call), so `working` drops immediately after the last task. Tracks the owning OS thread (`workingThread`) for inline re-entry:
   - `execute(task)` — run inside the call if not working, else queue; `defer(task)` — always queue
   - `access { … }` — run inline only if working on the calling thread (`accessible`), otherwise no-op
   - `accessOrExecute` / `accessOrDefer` — the typical "reentrant or queue" pattern
   - `capture()` / `release()` / `withCapture { … }` — access without a task, only if not working or working on the calling thread; never waits. `holds` counts captures only (the running task is `taskRunning`). Excess release, release on a non-owning thread and unreleased capture at task end are reported to `ErrorHandler`.
   - `relaxed` — not working, or the queue was empty when the current task started.
   - `suspendExecute { … }` — `suspendCancellableCoroutine` bridge (needs `kotlinx-coroutines-core`, an `api` dependency because the methods are inline): cancellation skips a not-yet-started task; task errors go to the coroutine, not to `ErrorHandler`, except `VirtualMachineError` (but `StackOverflowError`), which `ContinuationTask` also rethrows so `runTask` reports and rethrows it. Tasks are `ContinuationTask` objects so they can be failed when discarded.
   - All other errors (task, `access`, `withCapture`) go to `ErrorHandler` via `runTask`/`catchRunTaskError`: `InterruptedException` restores the flag, a fatal error is reported (once, see `handleCaughtError`) and rethrown (worker state is still cleaned up in `finally`); an error raised while the handler itself runs through this worker goes to the logger (`System.err` if it fails) to avoid loops.
   - `ErrorHandler` is never called under the worker lock: the handler may use the worker or wait for a thread that does.
   - A stopped assistant is an application error, so the worker has **no special state** for it: when `assistant.execute` refuses the next step (`false`: stopped, rejected or run inline), `discardQueue(reason)` reports it, discards the queue (`ContinuationTask`s fail with `IllegalStateException`) and ends work; later calls behave as usual (`execute` on an idle worker still runs inline, each refusal is reported again). The assistant is involved only when the queue is non-empty, so a stop (or an inline executor) goes unnoticed until a task is queued; a stop after the next step was accepted is not detected.
3. **`LivingWorker`** extends `Worker` with an `alive` flag; only the `*OnLive` variants are filtered by it, inherited `Worker` methods keep working after death. `die()` is immediate if not working or called on the working thread; otherwise it is queued after all previously passed tasks (and discarded with the queue if the assistant is stopped). `suspendExecuteOnLive` on a dead worker throws `IllegalStateException` (deliberately not `CancellationException`, which would hide the failure).

### Events (`event/`)

`EventChannel<E> = EventDispatcher<E> + EventDealer<E>`. Both implementations share the internal `EventObservers` registry and the same contract: **all calls (observe, cancel, dispatch, clear) take effect strictly in call order**, like `Worker` tasks. A call made by an observer during a delivery is queued after it, so an observer added / canceled / cleared during a delivery is unaffected by that delivery, and nested dispatches are delivered FIFO. The registry is never modified while it delivers, so it needs no snapshots or locks — keep it that way.

- `DirectEventChannel` — **not thread-safe**, intended for single-threaded contexts (typically inside a `Worker`). Its own FIFO of calls, drained in a loop (no recursion); a fatal error is rethrown and discards the queued calls.
- `WorkerEventChannel` — thread-safe; observe / cancel / clear go through `worker.execute`, dispatch through `worker.defer` (observers never run on the caller's thread).

Observer and emerger errors go to `ErrorHandler` via `ErrorHandler.protect` (fatal errors are reported and rethrown). The contract is documented on `EventChannel`. A removed / cleared observer drops its `fn` (a held `Cancelable` doesn't retain the closure). `manyObserversPerType` (4-arg constructor; the 3-arg / 2-arg secondary constructor keeps the trailing-lambda `ErrorHandler` syntax working) switches per-type storage from `ArrayList` to `LinkedHashSet` for O(1) cancel.

`EventEmerger.emerge` returns an immutable list, each type before its supertypes: `Shallow` — only the exact event class, `Deep(rootType)` — the class and all supertypes up to (and including) `rootType`. `Deep` uses Java reflection with a `ClassValue` cache (works for lambdas / hidden classes, doesn't pin classloaders); the library doesn't depend on kotlin-reflect.

### Keeper (`keeper/`)

`Keeper<I, E, M>` (`Keeper.kt`) — entity cache designed for entities that are held most of the time (e.g. players online) and read mostly while held:
- `hold` / `touchHold` return a `Lease<M>` (`AutoCloseable`): one-shot `release()`, `commit()` commits changes keeping the hold; `entity` / `commit` after release and a double release throw. `capture` / `touchCapture` (returns `Boolean`) use `Lease.use`.
- `get` / `touch` are read-only by contract (guaranteed by callers): changes go only through leases.
- "Release commits": an entity is saved only if a change was committed (lease released or `commit()`) since its last save. Uncommitted changes of a still-open lease are not saved (except on close).

`StorageKeeper` (`Closeable`) implements it over a `Storage<I, E>` (or three lambdas `load` / `save` / `free`). Invariants worth keeping:
- Timers only for unheld entities: planned on the last release or after a load by `get`, at most one per entry (`entry.timer`), never canceled on re-hold — a stale timer finds the entity held and does nothing, or replans itself for the rest of the idle time (`lastAccess`). Timers are canceled only by `flush()` / `close()`; `startTimer` cancels a task whose timer was dropped while scheduling. A refused timer is reported; a later release plans it again. Time comes from an injected `TimeSource` (tests: `TestTimeSource` + a `TimedAssistant` firing due tasks).
- `get` / `touch` of a `READY` entry are lock-free (volatile `state` / `holds` / `lastAccess`).
- `dirty` is set on release / `commit()` and cleared at save start. One `ReentrantLock` + `Condition` per entry for all waits (load, freeing, `saving`). Saves never overlap; the free decision waits for any save in progress (`awaitSaving` before deciding — without it a concurrent `save()` loses changes).
- The map is touched only via `computeIfAbsent` (creating the entry) and `remove`; an entry leaves it only in `FREEING` / `GONE` and becomes `GONE` after, so waiters retry without spinning. The assistant, `cancel` and `ErrorHandler` are never called under the entry lock. A failed load is thrown to its waiters with the cause, not repeated.
- `save()` / `flush()` / `close()` wait for saves in progress and re-save if dirty; `flush()` / `close()` also wait for frees by other threads (timers, concurrent close), so their result is reliable.
- `close()` guarantees that no entities are left: refuses new loads and holds (the `closed` check for a hold is under the entry lock, a finished load re-checks it and discards + frees the entity), waits for loads / frees, then `flush(entry, Flush.CLOSE)`: a held entity is reported to `ErrorHandler`, force-saved (even if not dirty), re-saved if a lease was released during the save, and freed with `holds = 0` (its later `release` / `commit` do nothing). Entities left (`READY` after the pass = failed save, or a load / free wait timed out) → `close()` throws `IllegalStateException` after processing all; it can be repeated. `LOADING` entries at the end are loads started after the close: they discard themselves.
- `Storage` errors: save / free failures go to the `ErrorHandler` via `handleCaughtError` (a failed save keeps the entity dirty and postpones the retry by `lifetime`; a failed free removes it anyway), load failures are thrown as `IllegalStateException` (fatal errors as is). No recursion detection: `Storage` must not access its keeper.

### Other building blocks

- `pool/` — `ObjectPool<T>` (`Closeable`) with `ArrayObjectPool` and the `pool.use { … }` extension. `ObjectAllocator` defines produce/clear/dispose hooks.
  - `ArrayObjectPool` is a lock-free, allocation-free Vyukov MPMC ring plus a `size` counter that reserves a slot *before* `clearInstance`, so overflowing / closed-pool instances are disposed without clearing. Capacity `0` disables pooling. `poll`/`offer` may spuriously report empty/full under contention — harmless (produce / dispose), don't "fix" it with spinning.
  - `tracking = true` (debug/tests only) keeps an identity map of taken instances with `take` stack traces: double / foreign `back`/`discard` throw without touching the instance; `outstanding` / `outstandingTraces()` expose leaks. Concurrency tests run with tracking on.
  - Errors are never routed to `ErrorHandler` here (deliberately): they propagate, but the instance is always disposed and secondary failures are attached via `addSuppressed`. `use` calls `discard` instead of `back` when `code` throws.
  - `pool.use { }` (element lease) vs `kotlin.io.use` (closes the pool): ours wins only when imported / in the same package.
- `collections/` — `ArrayQueue` (resizable circular buffer used by `Worker`), `KeyedSet` / `MutableKeyedSet` (set keyed by an extractor function), `ArrayOblivionQueue`, `BiMap`, `PrimitiveArrayList`, `ProgressiveValue`.
  - `KeyedSet` membership (`contains` / `remove` / `retainAll`) is by key only, while `equals` / `hashCode` compare elements; `add` and the builders replace an element with the same key (last wins). Factories use the internal `Map*KeyedSet.trusted(...)` to skip the key validation done by the public constructors.
  - `HashBiMap` is composed of two `HashMap`s; all views (`entries` / `keys` / `values`) keep the reverse index in sync, `entry.setValue` writes through the key (throws if the value belongs to another key or the entry was removed), and `replaceAll` is atomic.
- `Sluice` — `ReentrantReadWriteLock`-backed gate. Many threads `pass { … }` concurrently while open; `open()` / `close()` are exclusive transitions.

## Testing notes

`kotlin("test")` (JUnit Platform). Tests live under `src/test/kotlin` mirroring main packages. Concurrency tests (e.g. `TestSluiceConcurrent.kt`) exist alongside unit tests — keep them `@Test`-runnable from a single `./gradlew test` without external services. Keeper tests (`TestKeeper`) use `TestTimeSource` and a `TimedAssistant` that runs due tasks on `fireDue()` (never inline), and wait for keeper waiters by thread state (`TIMED_WAITING` = waiting inside the keeper, storage blocks use untimed waits) instead of `sleep`. `TestKeeperConcurrent` checks invariants inside a fake storage (one live copy, no save of a dead copy, saved values never go back) and counts changes as counter increments; workers pause between steps (`pauseNanos`) where timers must flush entities while others access them — without pauses entities are never idle and timer flushes are not exercised.

## Conventions

- Tab indentation, 4-space tab width (visible in every source file).
- Public concurrency utilities are usually annotated `@Volatile` on flags and `synchronized(lock)` for transitions; preserve both when extending.
- Errors that happen "below" a callback (during cancel / release / dispatch) are routed through `ErrorHandler.handleErrorFullSafety` rather than thrown — keep this discipline; throwing from those paths can corrupt state in `Worker`/`Keeper`.
