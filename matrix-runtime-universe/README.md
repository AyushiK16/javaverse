# Matrix Runtime Universe

Matrix Runtime Universe is a Java 17 project that records a small Java program's execution and turns it into a step-by-step memory timeline. The JDI tracer records stack frames, local variables, objects, and references as `RawStep` data. The memory engine builds snapshots with reference edges, runtime events, object states, and statistics. SQLite stores the snapshots, and the timeline service reads them back for navigation and display.

## Build

Requirements: a **JDK 17** installation and Maven. Run all commands below from the `matrix-runtime-universe` folder.

Check that Maven uses Java 17:

```bash
mvn -version
```

On macOS, select an installed JDK 17 for the current terminal if necessary:

```bash
export JAVA_HOME="$(/usr/libexec/java_home -v 17)"
```

Build and run the tests:

```bash
mvn clean test
```

Expected final result: `BUILD SUCCESS`.

## Run the main program

After building, write the dependency classpath to a generated file:

```bash
mvn dependency:build-classpath -Dmdep.outputFile=target/classpath.txt
```

The following commands use macOS/Linux shell syntax. Run a sample by its Java class name, without `.java`:

```bash
java --add-modules jdk.jdi -cp "target/classes:$(cat target/classpath.txt)" com.matrix.app.MatrixRuntimeApp Objects1
```

Class-name input resolves to `samples/<JavaClassName>.java`. These samples have no package declaration, matching the existing tracer's source-compilation and launch behavior. The tracer records at most 200 steps per run.

Alternatively, load a recorded JSON list of `RawStep` objects without launching the tracer:

```bash
java --add-modules jdk.jdi -cp "target/classes:$(cat target/classpath.txt)" com.matrix.app.MatrixRuntimeApp samples-output/StaticReferenceDemo.json
```

`MatrixRuntimeApp` builds snapshots with `DefaultSnapshotBuilder`, creates a session in `matrix.db`, saves the snapshots through `SnapshotRepository`, and reads every stored step back through `TimelineService`. Each printed step includes its source line, stack, heap, static references, reference edges, events, statistics, and available console output. Each invocation creates a new stored session; `matrix.db` is generated runtime data, not a source file to commit.

Use recordings with consecutive step numbers starting at zero, as produced by the tracer and expected by timeline navigation. The engine simulates garbage collection; it does not observe actual JVM collection. The current tracer supplies empty `newOutput` values, so its recordings do not contain the sample's `System.out` output. Existing SQLite dependencies may print an SLF4J missing-binding warning; no logging dependency change is needed to run the app.

## Sample recordings

| Behavior | Java sample | RawStep recording |
| --- | --- | --- |
| Objects, field changes, and shared references | `samples/Objects1.java` | `samples-output/Objects1.json` |
| Four connected linked-list nodes | `samples/LinkedListDemo.java` | `samples-output/LinkedListDemo.json` |
| Recursive calls and stack frames | `samples/Recursion.java` | `samples-output/Recursion.json` |
| Objects becoming unreachable | `samples/GarbageDemo.java` | `samples-output/GarbageDemo.json` |
| An object kept reachable by a static field | `samples/StaticReferenceDemo.java` | `samples-output/StaticReferenceDemo.json` |

Regenerate these five recordings with the tracer:

```bash
java --add-modules jdk.jdi -cp "target/classes:$(cat target/classpath.txt)" com.matrix.tracer.TracerDemo
```

This overwrites those five JSON files in `samples-output/`. `Hello.java` remains an additional basic sample used by the existing tracer tests.

## Folder structure

```text
matrix-runtime-universe/
├── pom.xml
├── README.md
├── samples/                     Java programs to trace
├── samples-output/              JSON lists of RawStep recordings
├── src/
│   ├── main/java/com/matrix/
│   │   ├── app/                 MatrixRuntimeApp entry point
│   │   ├── model/               Shared data contract
│   │   ├── tracer/              JDI tracing and RawStep JSON support
│   │   ├── engine/              Snapshots, reachability, events, simulated GC
│   │   ├── storage/             SQLite persistence and snapshot JSON support
│   │   └── timeline/            Navigation and snapshot differences
│   └── test/java/com/matrix/    Existing module tests
├── tmp-compiled/                Generated sample .class files
├── target/                      Generated Maven build output
└── matrix.db                    Generated SQLite database after running the app
```

The shared `com.matrix.model` classes and the `StepProducer`, `SnapshotBuilder`, `SnapshotRepository`, and `TimelineService` contracts must be coordinated with all three contributors before changing them.

## Storage and Timeline

The `com.matrix.storage` and `com.matrix.timeline` packages persist execution sessions in SQLite, export/import timelines as pretty-printed JSON, and provide time-slider navigation and snapshot diffing.

### What It Does
- **SQLite Persistence (`com.matrix.storage`)**:
  - `DatabaseManager`: Opens a SQLite connection (`matrix.db` by default, or `":memory:"` for tests), enables `PRAGMA foreign_keys = ON`, and initializes normalized tables (`sessions`, `snapshots`, `stack_frames`, `frame_locals`, `heap_objects`, `object_fields`, `edges`, `events`, `static_refs`) with `ON DELETE CASCADE` and an index on `(session_id, step_number)`.
  - `SqliteSnapshotRepository`: Implements `SnapshotRepository` using JDBC `PreparedStatement`, atomic transactions, and batch inserts to save and reconstruct complete `Snapshot` timelines in exact step and insertion order.
  - `SessionInfo`: Lightweight metadata summary (`sessionId`, `programName`, `createdAt`, `stepCount`) for listing saved runs.
  - `SessionExporter`: Serializes and deserializes `List<Snapshot>` to and from pretty-printed JSON files using Gson so UI or external tools can inspect recorded runs.
- **Timeline Navigation & Diffing (`com.matrix.timeline`)**:
  - `TimelineService`: Tracks the active step index (`0`-based) for a session and supports bounded navigation (`current()`, `next()`, `previous()`, `goTo(step)`), event-driven jumping (`jumpToNextEventOfType(EventType)`), and step-to-step comparison (`diff(fromStep, toStep)`).
  - `SnapshotDiffer` & `SnapshotDiff`: Computes added, removed, and modified heap object IDs, added and removed `ReferenceEdge` arrows, and stack depth changes between any two snapshots.

### How to Use It
1. **Store a Session**: Instantiate `SqliteSnapshotRepository` (with `"matrix.db"` or `":memory:"`), call `createSession(programName, sourceCode)` to obtain a `sessionId`, and call `saveSnapshots(sessionId, snapshots)`.
2. **Navigate the Timeline**: Create `new TimelineService(repository, sessionId)` and move across steps with `next()`, `previous()`, `goTo(step)`, or `jumpToNextEventOfType(EventType.GC_RUN)`. Out-of-bounds indices clamp safely to `[0, totalSteps - 1]`.
3. **Compare Steps & Export JSON**: Call `timeline.diff(fromStep, toStep)` (or `SnapshotDiffer.diff(snapA, snapB)`) to inspect state changes, and use `SessionExporter.exportToJson(...)` / `SessionExporter.importFromJson(...)` to read or write formatted JSON files.

### Example

```java
import com.matrix.engine.DefaultSnapshotBuilder;
import com.matrix.model.EventType;
import com.matrix.model.RawStep;
import com.matrix.model.Snapshot;
import com.matrix.storage.SessionExporter;
import com.matrix.storage.SqliteSnapshotRepository;
import com.matrix.timeline.SnapshotDiff;
import com.matrix.timeline.TimelineService;

import java.util.List;

// 1. Build snapshots from tracer steps and save them to SQLite
List<Snapshot> snapshots = new DefaultSnapshotBuilder().build(rawSteps);
SqliteSnapshotRepository repo = new SqliteSnapshotRepository("matrix.db");
long sessionId = repo.createSession("GarbageDemo.java", sourceCode);
repo.saveSnapshots(sessionId, snapshots);

// 2. Scrub through the timeline and jump to events
TimelineService timeline = new TimelineService(repo, sessionId);
Snapshot first = timeline.current();                       // step 0
Snapshot second = timeline.next();                         // step 1
Snapshot gcStep = timeline.jumpToNextEventOfType(EventType.GC_RUN);
Snapshot last = timeline.goTo(timeline.getTotalSteps() - 1);

// 3. Compare two steps and export the session to pretty-printed JSON
SnapshotDiff diff = timeline.diff(0, last.getStepNumber());
SessionExporter.exportToJson(repo, sessionId, "target/garbage-demo-snapshots.json");
