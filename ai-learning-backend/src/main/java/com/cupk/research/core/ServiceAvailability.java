package com.cupk.research.core;

import com.cupk.aiacademy.model.RuntimeModelPolicy;
import com.cupk.aiacademy.model.RuntimeModelProperties;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/** Process-local last invocation per role. Never store prompts, endpoints, names or errors. */
final class ServiceAvailability {
    private static final Duration RECENT = Duration.ofMinutes(15);
    private record Observation(boolean success, Instant time) {}
    private final Map<String,Observation> latest = new ConcurrentHashMap<>();

    void observed(String role, boolean success) {
        latest.put(role, new Observation(success, Instant.now()));
    }

    Map<String,Object> snapshot(RuntimeModelProperties models, String python, String worker, Instant now) {
        var result = new LinkedHashMap<String,Object>();
        for (String role : List.of("generation", "planning", "embedding", "ocr")) {
            var endpoint = models.endpoint(role);
            String status = endpoint == null ? "MODEL_NOT_CONFIGURED" : RuntimeModelPolicy.status(endpoint);
            result.put(role, row(status, latest.get(role), now));
        }
        String chart = installed(python, worker) ? "CHART_UNVERIFIED" : "CHART_MISSING";
        result.put("chart", row(chart, latest.get("chart"), now));
        return result;
    }

    private Map<String,String> row(String status, Observation last, Instant now) {
        if (!status.equals("CONFIGURED_UNVERIFIED") && !status.equals("CHART_UNVERIFIED"))
            return Map.of("status", status, "availability", "UNAVAILABLE", "checkedAt", now.toString());
        if (last == null || last.time().isAfter(now))
            return Map.of("status", status, "availability", "UNVERIFIED", "checkedAt", now.toString());
        String state = last.time().plus(RECENT).isBefore(now) ? "STALE"
                : last.success() ? "RECENT_SUCCESS" : "RECENT_FAILURE";
        return Map.of("status", status, "availability", state, "checkedAt", now.toString(),
                "observedAt", last.time().toString());
    }

    // This is a local installation check, not a test run or a claim that all dependencies work.
    private static boolean installed(String python, String worker) {
        if (python == null || python.isBlank() || worker == null || worker.isBlank()) return false;
        try {
            Path script = Path.of(worker);
            if (!Files.isRegularFile(script) || !Files.isReadable(script)) return false;
            Path executable = Path.of(python);
            if (executable.isAbsolute() || executable.getParent() != null) return runnable(executable);
            String path = System.getenv("PATH");
            if (path == null) return false;
            for (String item : path.split(Pattern.quote(File.pathSeparator))) {
                if (item.isBlank()) continue;
                try {
                    if (runnable(Path.of(item).resolve(executable))) return true;
                } catch (InvalidPathException ignored) { /* Ignore an unrelated invalid PATH entry. */ }
            }
        } catch (InvalidPathException | SecurityException ignored) { /* Never expose paths. */ }
        return false;
    }

    private static boolean runnable(Path executable) {
        if (Files.isRegularFile(executable) && Files.isExecutable(executable)) return true;
        if (File.separatorChar != '\\' || executable.toString().toLowerCase(Locale.ROOT).endsWith(".exe"))
            return false;
        var windowsPath = Path.of(executable + ".exe");
        return Files.isRegularFile(windowsPath) && Files.isExecutable(windowsPath);
    }
}
