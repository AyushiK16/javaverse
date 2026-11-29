# Memory Engine

The memory engine (package `com.matrix.engine`) turns the tracer's raw recording into a full memory timeline. It does not run any Java code itself. It only reads `RawStep` data and produces `Snapshot` data.

## How to use it

```java
List<RawStep> steps = new RawStepJson().load("samples-output/GarbageDemo.json");
List<Snapshot> snapshots = new DefaultSnapshotBuilder().build(steps);
```

- `new DefaultSnapshotBuilder()` runs garbage collection every 10 steps.
- `new DefaultSnapshotBuilder(int gcInterval)` uses your own interval (must be 1 or more, otherwise `IllegalArgumentException`).
- The result has exactly one `Snapshot` per `RawStep`, in the same order.
- Each call to `build` starts fresh, so one builder can be reused for many recordings.

## What the tracer gives us, and what the engine adds

The tracer records, at each step, the stack frames, the objects it can reach, and the static references. The engine adds:

| Added by the engine | Meaning |
| --- | --- |
| Reference edges | One arrow per reference: from a stack variable (`STACK`, source id = frame index), a static field (`STATIC`, source id = -1) or an object field (`OBJECT`, source id = object id) to a target object. |
| Object status | `LIVE`, `UNREACHABLE` or `COLLECTED`. |
| Events | What happened at this step compared with the step before. |
| Stats | `liveObjects`, `unreachableObjects`, `collectedSoFar`, `stackDepth`. |
| Console output | The output so far, built up from each step's new output. |

## Garbage collection rules (simulated)

The engine simulates garbage collection. It does not watch the real JVM.

1. **Mark.** At every step, objects reachable from a stack variable or a static field (directly or through other objects) are `LIVE`. Objects no longer reachable become `UNREACHABLE`. If an unreachable object becomes reachable again, it goes back to `LIVE`.
2. **Sweep.** On a GC step, every `UNREACHABLE` object becomes `COLLECTED`. A GC step is any step that is a multiple of the GC interval (step 0 is never a GC step), and always the last step of the recording.
3. A `COLLECTED` object is shown in that one snapshot and is gone from the next one.
4. Marking and sweeping can happen in the same step.

Because the tracer only lists reachable objects, the engine keeps its own copy of every object it has seen. That is how unreachable objects can still be shown until they are collected.

## Events

Events are listed in this order for each step:

1. `FRAME_PUSHED` / `FRAME_POPPED`: a method started or ended.
2. `OBJECT_CREATED`: a new object appeared.
3. `REFERENCE_REMOVED`: a reference was cleared or changed.
4. `REFERENCE_ADDED`: a new reference was set.
5. `VALUE_CHANGED`: a plain value changed.
6. `OBJECT_UNREACHABLE`: an object lost its last reference.
7. `GC_RUN`: garbage collection ran (the last snapshot of every run has one).
8. `OBJECT_COLLECTED`: an object was removed by garbage collection.

The first step always has a `FRAME_PUSHED` event for `main`. A `REFERENCE_REMOVED` event is skipped when the source object disappeared or the frame was popped, because nothing was really "cleared" there.

## Rules for the data

- Step numbers start at 0 and have no gaps.
- Stack index 0 is `main`.
- Strings and boxed numbers are stored as text in the plain-value maps.
- A reference that is `null` is left out of the reference maps and shown as `null` in the plain values.

## Known limits

- Garbage collection is simulated, so it does not match what the real JVM would do.
- The current tracer sends empty `newOutput`, so recordings contain no `System.out` text.

## Tests

- `com.matrix.engine.*Test`: 61 unit tests for each engine part.
- `RealRecordingsTest`: runs all five recordings in `samples-output/` through the engine and checks continuous steps, valid edges, matching stats, collected objects and `GC_RUN`.
- `com.matrix.integration.EndToEndTest`: recording, engine, SQLite, timeline, and checks that stored data equals the engine's output.