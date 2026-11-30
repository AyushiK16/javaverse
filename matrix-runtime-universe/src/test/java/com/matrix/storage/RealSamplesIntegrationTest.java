package com.matrix.storage;

import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;
import com.matrix.engine.DefaultSnapshotBuilder;
import com.matrix.model.EventType;
import com.matrix.model.RawStep;
import com.matrix.model.RuntimeEvent;
import com.matrix.model.Snapshot;
import com.matrix.timeline.TimelineService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Integration tests verifying Person 3's Storage, JSON Export, and Timeline
 * against real snapshots built by Person 2's DefaultSnapshotBuilder from Person 1's samples-output/*.json.
 */
class RealSamplesIntegrationTest {

    private static final List<String> SAMPLE_FILES = List.of(
            "GarbageDemo.json",
            "LinkedListDemo.json",
            "Objects1.json",
            "Recursion.json",
            "StaticReferenceDemo.json"
    );

    private static final Gson GSON = new Gson();
    private static final Type RAW_STEP_LIST_TYPE = new TypeToken<List<RawStep>>() {}.getType();

    private List<Snapshot> buildRealSnapshots(String sampleFileName) throws Exception {
        Path samplePath = Paths.get("samples-output", sampleFileName);
        assertTrue(Files.exists(samplePath), "Sample file must exist: " + samplePath.toAbsolutePath());

        String rawJson = Files.readString(samplePath, StandardCharsets.UTF_8);
        List<RawStep> rawSteps = GSON.fromJson(rawJson, RAW_STEP_LIST_TYPE);
        assertNotNull(rawSteps, "RawStep list should not be null for " + sampleFileName);
        assertFalse(rawSteps.isEmpty(), "RawStep list should not be empty for " + sampleFileName);

        List<Snapshot> snapshots = new DefaultSnapshotBuilder().build(rawSteps);
        assertNotNull(snapshots, "Built snapshots should not be null for " + sampleFileName);
        assertEquals(rawSteps.size(), snapshots.size(),
                "Snapshot count should match RawStep count for " + sampleFileName);
        return snapshots;
    }

    @Test
    void testAllFiveRealSamplesRoundTripInSqlite() throws Exception {
        SqliteSnapshotRepository repo = new SqliteSnapshotRepository(":memory:");
        try {
            for (String sampleFile : SAMPLE_FILES) {
                List<Snapshot> expectedSnapshots = buildRealSnapshots(sampleFile);

                long sessionId = repo.createSession(sampleFile, "// loaded from " + sampleFile);
                repo.saveSnapshots(sessionId, expectedSnapshots);

                assertEquals(expectedSnapshots.size(), repo.getStepCount(sessionId),
                        "Stored step count mismatch for " + sampleFile);

                // Verify getAllSnapshots returns identical snapshots in exact step order
                List<Snapshot> loadedAll = repo.getAllSnapshots(sessionId);
                assertEquals(expectedSnapshots.size(), loadedAll.size());
                for (int i = 0; i < expectedSnapshots.size(); i++) {
                    SqliteSnapshotRepositoryTest.assertSnapshotsEqual(expectedSnapshots.get(i), loadedAll.get(i));
                }

                // Verify individual getSnapshot(sessionId, step) matches as well
                for (int step = 0; step < expectedSnapshots.size(); step++) {
                    Snapshot singleLoaded = repo.getSnapshot(sessionId, step);
                    assertNotNull(singleLoaded, "Missing step " + step + " for " + sampleFile);
                    SqliteSnapshotRepositoryTest.assertSnapshotsEqual(expectedSnapshots.get(step), singleLoaded);
                }
            }
        } finally {
            repo.getDatabaseManager().close();
        }
    }

    @Test
    void testTimelineControlsAndEventJumpingOnAllRealSamples() throws Exception {
        SqliteSnapshotRepository repo = new SqliteSnapshotRepository(":memory:");
        try {
            for (String sampleFile : SAMPLE_FILES) {
                List<Snapshot> snapshots = buildRealSnapshots(sampleFile);
                long sessionId = repo.createSession(sampleFile, "// timeline test for " + sampleFile);
                repo.saveSnapshots(sessionId, snapshots);

                TimelineService timeline = new TimelineService(repo, sessionId);
                int total = timeline.getTotalSteps();
                assertEquals(snapshots.size(), total);

                // 1. Starts at first step (step 0)
                assertEquals(0, timeline.getCurrentStep());
                assertEquals(0, timeline.current().getStepNumber());

                // 2. Boundary safety at first step: previous() and negative goTo() do not crash
                assertEquals(0, timeline.previous().getStepNumber());
                assertEquals(0, timeline.goTo(-10).getStepNumber());
                assertEquals(0, timeline.getCurrentStep());

                // 3. Step forward through entire timeline with next()
                for (int expectedStep = 1; expectedStep < total; expectedStep++) {
                    Snapshot nextSnap = timeline.next();
                    assertNotNull(nextSnap);
                    assertEquals(expectedStep, nextSnap.getStepNumber());
                    assertEquals(expectedStep, timeline.getCurrentStep());
                }

                // 4. Boundary safety at last step: next() and out-of-range goTo() do not crash
                int lastStep = total - 1;
                assertEquals(lastStep, timeline.next().getStepNumber());
                assertEquals(lastStep, timeline.goTo(total + 50).getStepNumber());
                assertEquals(lastStep, timeline.getCurrentStep());

                // 5. Jump to first, middle, last, and step backward with previous()
                assertEquals(0, timeline.goTo(0).getStepNumber());
                int midStep = total / 2;
                assertEquals(midStep, timeline.goTo(midStep).getStepNumber());
                if (midStep > 0) {
                    assertEquals(midStep - 1, timeline.previous().getStepNumber());
                }
                assertEquals(lastStep, timeline.goTo(lastStep).getStepNumber());

                // 6. Find steps by EventType from step 0
                Set<EventType> presentEventTypes = EnumSet.noneOf(EventType.class);
                for (Snapshot s : snapshots) {
                    for (RuntimeEvent ev : s.getEvents()) {
                        presentEventTypes.add(ev.getType());
                    }
                }

                if ("GarbageDemo.json".equals(sampleFile)) {
                    assertTrue(presentEventTypes.contains(EventType.GC_RUN),
                            "GarbageDemo should contain GC_RUN events");
                    assertTrue(presentEventTypes.contains(EventType.OBJECT_COLLECTED),
                            "GarbageDemo should contain OBJECT_COLLECTED events");
                }

                for (EventType type : presentEventTypes) {
                    timeline.goTo(0);
                    Snapshot found = timeline.jumpToNextEventOfType(type);
                    if (found != null) {
                        assertTrue(found.getStepNumber() > 0);
                        assertEquals(found.getStepNumber(), timeline.getCurrentStep());
                        boolean hasMatchingEvent = found.getEvents().stream()
                                .anyMatch(e -> e.getType() == type);
                        assertTrue(hasMatchingEvent,
                                "Jumped snapshot must contain event type " + type + " in " + sampleFile);
                    }
                }
            }
        } finally {
            repo.getDatabaseManager().close();
        }
    }

    @Test
    void testPrettyPrintedJsonExportAndReimportOnRealSample(@TempDir Path tempDir) throws Exception {
        SqliteSnapshotRepository repo = new SqliteSnapshotRepository(":memory:");
        try {
            List<Snapshot> original = buildRealSnapshots("LinkedListDemo.json");
            long sessionId = repo.createSession("LinkedListDemo.json", "// export test");
            repo.saveSnapshots(sessionId, original);

            // 1. Export from repository
            Path repoExportFile = tempDir.resolve("linkedlist-from-repo.json");
            SessionExporter.exportToJson(repo, sessionId, repoExportFile.toString());

            String jsonContent = Files.readString(repoExportFile, StandardCharsets.UTF_8);
            assertTrue(jsonContent.contains("\n  "), "Exported JSON should be pretty-printed with indentation");

            List<Snapshot> reimportedFromRepo = SessionExporter.importFromJson(repoExportFile.toString());
            assertEquals(original.size(), reimportedFromRepo.size());
            for (int i = 0; i < original.size(); i++) {
                SqliteSnapshotRepositoryTest.assertSnapshotsEqual(original.get(i), reimportedFromRepo.get(i));
            }

            // 2. Direct export from List<Snapshot>
            Path directExportFile = tempDir.resolve("linkedlist-direct.json");
            SessionExporter.exportToJson(original, directExportFile.toString());

            List<Snapshot> reimportedDirect = SessionExporter.importFromJson(directExportFile.toString());
            assertEquals(original.size(), reimportedDirect.size());
            for (int i = 0; i < original.size(); i++) {
                SqliteSnapshotRepositoryTest.assertSnapshotsEqual(original.get(i), reimportedDirect.get(i));
            }
        } finally {
            repo.getDatabaseManager().close();
        }
    }
}