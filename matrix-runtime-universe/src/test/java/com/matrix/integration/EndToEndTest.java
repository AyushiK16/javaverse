package com.matrix.integration;

import com.matrix.engine.DefaultSnapshotBuilder;
import com.matrix.model.EventType;
import com.matrix.model.ObjectInfo;
import com.matrix.model.RawStep;
import com.matrix.model.RuntimeEvent;
import com.matrix.model.Snapshot;
import com.matrix.model.StackFrameInfo;
import com.matrix.storage.DatabaseManager;
import com.matrix.storage.SnapshotRepository;
import com.matrix.storage.SqliteSnapshotRepository;
import com.matrix.timeline.TimelineService;
import com.matrix.tracer.RawStepJson;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Runs a real recording through every part: recording -> engine -> SQLite -> timeline.
 * Each run saves its own session in matrix.db and deletes it again at the end.
 */
class EndToEndTest {

    private static final String[] RECORDINGS = {
            "Objects1", "LinkedListDemo", "Recursion", "GarbageDemo", "StaticReferenceDemo"
    };

    /** One recording that has been built, saved and is ready to be navigated. */
    private static class Run implements AutoCloseable {
        final List<Snapshot> built;
        final DatabaseManager database;
        final SnapshotRepository repository;
        final long sessionId;
        final TimelineService timeline;

        Run(String name) throws Exception {
            List<RawStep> steps = new RawStepJson().load("samples-output/" + name + ".json");
            built = new DefaultSnapshotBuilder().build(steps);
            database = new DatabaseManager();
            repository = new SqliteSnapshotRepository(database);
            sessionId = repository.createSession("e2e-" + name, "");
            repository.saveSnapshots(sessionId, built);
            timeline = new TimelineService(repository, sessionId);
        }

        @Override
        public void close() throws Exception {
            try {
                repository.deleteSession(sessionId);
            } finally {
                database.close();
            }
        }
    }

    private static List<String> heapKeys(Snapshot s) {
        List<String> keys = new ArrayList<>();
        for (ObjectInfo o : s.getHeap()) {
            keys.add(o.getId() + "|" + o.getClassName() + "|" + o.getStatus()
                    + "|" + new TreeMap<>(o.getPrimitiveFields())
                    + "|" + new TreeMap<>(o.getReferenceFields()));
        }
        Collections.sort(keys);
        return keys;
    }

    private static List<String> eventKeys(Snapshot s) {
        List<String> keys = new ArrayList<>();
        for (RuntimeEvent e : s.getEvents()) {
            keys.add(e.getType() + "|" + e.getObjectId() + "|" + e.getDescription());
        }
        Collections.sort(keys);
        return keys;
    }

    @Test
    void everyStepComesBackFromStorageUnchanged() throws Exception {
        for (String name : RECORDINGS) {
            try (Run run = new Run(name)) {
                assertEquals(run.built.size(), run.timeline.getTotalSteps(), name + ": step count");
                for (int i = 0; i < run.built.size(); i++) {
                    Snapshot expected = run.built.get(i);
                    Snapshot actual = run.timeline.goTo(i);
                    String where = name + " step " + i;

                    assertNotNull(actual, where + ": missing from storage");
                    assertEquals(expected.getStepNumber(), actual.getStepNumber(), where + ": step number");
                    assertEquals(expected.getLineNumber(), actual.getLineNumber(), where + ": line number");
                    assertEquals(expected.getConsoleOutput(), actual.getConsoleOutput(), where + ": console");
                    assertEquals(new TreeMap<>(expected.getStaticReferences()),
                            new TreeMap<>(actual.getStaticReferences()), where + ": statics");
                    assertEquals(new TreeMap<>(expected.getStats()),
                            new TreeMap<>(actual.getStats()), where + ": stats");

                    assertEquals(expected.getStack().size(), actual.getStack().size(), where + ": stack size");
                    for (int f = 0; f < expected.getStack().size(); f++) {
                        StackFrameInfo ef = expected.getStack().get(f);
                        StackFrameInfo af = actual.getStack().get(f);
                        assertEquals(ef.getClassName(), af.getClassName(), where + ": frame class");
                        assertEquals(ef.getMethodName(), af.getMethodName(), where + ": frame method");
                        assertEquals(ef.getLineNumber(), af.getLineNumber(), where + ": frame line");
                        assertEquals(new TreeMap<>(ef.getPrimitiveLocals()),
                                new TreeMap<>(af.getPrimitiveLocals()), where + ": frame values");
                        assertEquals(new TreeMap<>(ef.getReferenceLocals()),
                                new TreeMap<>(af.getReferenceLocals()), where + ": frame references");
                    }

                    assertEquals(heapKeys(expected), heapKeys(actual), where + ": heap");
                    assertEquals(expected.getEdges().size(), actual.getEdges().size(), where + ": edge count");
                    assertEquals(new HashSet<>(expected.getEdges()),
                            new HashSet<>(actual.getEdges()), where + ": edges");
                    assertEquals(eventKeys(expected), eventKeys(actual), where + ": events");
                }
            }
        }
    }

    @Test
    void navigationStaysInsideTheTimeline() throws Exception {
        for (String name : RECORDINGS) {
            try (Run run = new Run(name)) {
                int last = run.timeline.getTotalSteps() - 1;
                assertEquals(0, run.timeline.goTo(0).getStepNumber(), name + ": first step");
                assertEquals(0, run.timeline.previous().getStepNumber(), name + ": previous at first step");
                assertEquals(1, run.timeline.next().getStepNumber(), name + ": next");
                assertEquals(last, run.timeline.goTo(1_000_000).getStepNumber(), name + ": jump past the end");
                assertEquals(last, run.timeline.next().getStepNumber(), name + ": next at last step");
                assertEquals(last - 1, run.timeline.previous().getStepNumber(), name + ": previous");
            }
        }
    }

    @Test
    void garbageDemoEventJumpsLandOnTheRightSteps() throws Exception {
        try (Run run = new Run("GarbageDemo")) {
            run.timeline.goTo(0);

            Snapshot unreachable = run.timeline.jumpToNextEventOfType(EventType.OBJECT_UNREACHABLE);
            assertNotNull(unreachable);
            assertEquals(11, unreachable.getStepNumber());

            Snapshot collected = run.timeline.jumpToNextEventOfType(EventType.OBJECT_COLLECTED);
            assertNotNull(collected);
            assertEquals(13, collected.getStepNumber());

            assertNull(run.timeline.jumpToNextEventOfType(EventType.OBJECT_COLLECTED));
            assertEquals(13, run.timeline.getCurrentStep());
        }
    }

    @Test
    void diffBetweenTwoStepsWorks() throws Exception {
        for (String name : RECORDINGS) {
            try (Run run = new Run(name)) {
                assertNotNull(run.timeline.diff(0, run.timeline.getTotalSteps() - 1), name + ": diff");
            }
        }
    }
}