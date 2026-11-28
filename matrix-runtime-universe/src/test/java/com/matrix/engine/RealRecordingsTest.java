package com.matrix.engine;

import com.matrix.model.EventType;
import com.matrix.model.ObjectInfo;
import com.matrix.model.ObjectStatus;
import com.matrix.model.RawStep;
import com.matrix.model.ReferenceEdge;
import com.matrix.model.RuntimeEvent;
import com.matrix.model.Snapshot;
import com.matrix.tracer.RawStepJson;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/** Runs the engine on the five real recordings made by the tracer (samples-output/). */
class RealRecordingsTest {

    private static final String[] RECORDINGS = {
            "Objects1", "LinkedListDemo", "Recursion", "GarbageDemo", "StaticReferenceDemo"
    };

    private static List<RawStep> load(String name) throws IOException {
        return new RawStepJson().load("samples-output/" + name + ".json");
    }

    private static List<Snapshot> build(String name) throws IOException {
        return new DefaultSnapshotBuilder().build(load(name));
    }

    @Test
    void oneSnapshotPerRecordedStep() throws IOException {
        for (String name : RECORDINGS) {
            int recorded = load(name).size();
            assertTrue(recorded > 0, name + ": recording is empty");
            assertEquals(recorded, build(name).size(), name + ": snapshot count");
        }
    }

    @Test
    void stepNumbersAreContinuousFromZero() throws IOException {
        for (String name : RECORDINGS) {
            List<Snapshot> snaps = build(name);
            for (int i = 0; i < snaps.size(); i++) {
                assertEquals(i, snaps.get(i).getStepNumber(), name + ": step number at index " + i);
            }
        }
    }

    @Test
    void everyEdgePointsToAnObjectInTheHeap() throws IOException {
        for (String name : RECORDINGS) {
            for (Snapshot s : build(name)) {
                Set<Long> ids = new HashSet<>();
                for (ObjectInfo o : s.getHeap()) {
                    ids.add(o.getId());
                }
                for (ReferenceEdge e : s.getEdges()) {
                    assertTrue(ids.contains(e.getTargetId()),
                            name + " step " + s.getStepNumber() + ": edge to missing object " + e);
                    if ("OBJECT".equals(e.getSourceKind())) {
                        assertTrue(ids.contains(e.getSourceId()),
                                name + " step " + s.getStepNumber() + ": edge from missing object " + e);
                    }
                }
            }
        }
    }

    @Test
    void statsMatchTheSnapshot() throws IOException {
        for (String name : RECORDINGS) {
            for (Snapshot s : build(name)) {
                int live = 0;
                int unreachable = 0;
                for (ObjectInfo o : s.getHeap()) {
                    if (o.getStatus() == ObjectStatus.LIVE) live++;
                    if (o.getStatus() == ObjectStatus.UNREACHABLE) unreachable++;
                }
                String where = name + " step " + s.getStepNumber();
                assertEquals(live, (int) s.getStats().get("liveObjects"), where + ": liveObjects");
                assertEquals(unreachable, (int) s.getStats().get("unreachableObjects"), where + ": unreachableObjects");
                assertEquals(s.getStack().size(), (int) s.getStats().get("stackDepth"), where + ": stackDepth");
            }
        }
    }

    @Test
    void collectedObjectsAppearOnceAndAreCountedCorrectly() throws IOException {
        for (String name : RECORDINGS) {
            Set<Long> everCollected = new HashSet<>();
            for (Snapshot s : build(name)) {
                String where = name + " step " + s.getStepNumber();
                for (ObjectInfo o : s.getHeap()) {
                    assertFalse(everCollected.contains(o.getId()),
                            where + ": object " + o.getId() + " shown again after it was collected");
                }
                for (ObjectInfo o : s.getHeap()) {
                    if (o.getStatus() == ObjectStatus.COLLECTED) {
                        everCollected.add(o.getId());
                    }
                }
                assertEquals(everCollected.size(), (int) s.getStats().get("collectedSoFar"),
                        where + ": collectedSoFar");
            }
        }
    }

    @Test
    void lastSnapshotOfEveryRunHasAGcRunEvent() throws IOException {
        for (String name : RECORDINGS) {
            List<Snapshot> snaps = build(name);
            Snapshot last = snaps.get(snaps.size() - 1);
            boolean found = false;
            for (RuntimeEvent e : last.getEvents()) {
                if (e.getType() == EventType.GC_RUN) found = true;
            }
            assertTrue(found, name + ": last snapshot has no GC_RUN event");
        }
    }

    @Test
    void garbageDemoEndsWithTwoCollectedObjects() throws IOException {
        List<Snapshot> snaps = build("GarbageDemo");
        Snapshot last = snaps.get(snaps.size() - 1);
        assertEquals(2, (int) last.getStats().get("collectedSoFar"));
    }
}