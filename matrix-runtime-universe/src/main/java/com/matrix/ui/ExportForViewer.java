package com.matrix.ui;

import com.google.gson.Gson;
import com.matrix.engine.DefaultSnapshotBuilder;
import com.matrix.model.RawStep;
import com.matrix.model.Snapshot;
import com.matrix.tracer.RawStepJson;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * Builds snapshots for the five sample recordings and writes them to ui/data.js,
 * so that ui/index.html can show them (a plain script file works when you
 * double-click the page, a separate .json file would be blocked by the browser).
 *
 * Run from the matrix-runtime-universe folder.
 */
public class ExportForViewer {

    private static final String[] RECORDINGS = {
            "GarbageDemo", "Objects1", "LinkedListDemo", "Recursion", "StaticReferenceDemo"
    };

    public static void main(String[] args) throws Exception {
        Gson gson = new Gson();
        StringBuilder js = new StringBuilder("window.MATRIX_SESSIONS = {\n");

        for (int i = 0; i < RECORDINGS.length; i++) {
            String name = RECORDINGS[i];
            List<RawStep> steps = new RawStepJson().load("samples-output/" + name + ".json");
            List<Snapshot> snapshots = new DefaultSnapshotBuilder().build(steps);
            js.append("  ").append(gson.toJson(name)).append(": ").append(gson.toJson(snapshots));
            js.append(i < RECORDINGS.length - 1 ? ",\n" : "\n");
            System.out.println(name + ": " + snapshots.size() + " snapshots");
        }
        js.append("};\n");

        Path out = Path.of("ui", "data.js");
        Files.createDirectories(out.getParent());
        Files.writeString(out, js.toString(), StandardCharsets.UTF_8);
        System.out.println("Wrote " + out.toAbsolutePath());
    }
}