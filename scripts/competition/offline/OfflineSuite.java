import java.io.BufferedWriter;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Arrays;
import org.junit.platform.engine.TestExecutionResult;
import org.junit.platform.engine.discovery.DiscoverySelectors;
import org.junit.platform.engine.support.descriptor.MethodSource;
import org.junit.platform.launcher.TestExecutionListener;
import org.junit.platform.launcher.TestIdentifier;
import org.junit.platform.launcher.core.LauncherDiscoveryRequestBuilder;
import org.junit.platform.launcher.core.LauncherFactory;
import org.junit.platform.launcher.listeners.SummaryGeneratingListener;

/** The offline Python verifier owns final status. Record only test IDs, counts and failure locations. */
public final class OfflineSuite implements TestExecutionListener {
    private final BufferedWriter out;

    private OfflineSuite(BufferedWriter out) {
        this.out = out;
    }

    private synchronized void row(Object... fields) {
        try {
            for (int i = 0; i < fields.length; ++i) {
                if (i != 0) out.write('\t');
                out.write(fields[i].toString());
            }
            out.newLine();
            out.flush();
        } catch (IOException error) {
            throw new UncheckedIOException(error);
        }
    }

    private void record(TestIdentifier id, String status) {
        if (!id.isTest()) return;
        if (id.getSource().orElse(null) instanceof MethodSource source) {
            row("CASE", source.getClassName(), source.getMethodName(), status);
        } else {
            row("CASE", "unknown", "unknown", status);
        }
    }

    @Override
    public void executionSkipped(TestIdentifier id, String reason) {
        record(id, "SKIPPED");
    }

    @Override
    public void executionFinished(TestIdentifier id, TestExecutionResult result) {
        record(id, result.getStatus().name());
        result.getThrowable().ifPresent(failure -> {
            // Never export messages, fixture content, environment variables, or full stack traces.
            for (int depth = 0; failure != null && depth < 8; ++depth, failure = failure.getCause()) {
                String location = Arrays.stream(failure.getStackTrace())
                        .filter(frame -> frame.getClassName().startsWith("com.cupk.research."))
                        .map(frame -> frame.getClassName() + "." + frame.getMethodName()
                                + ":" + frame.getLineNumber())
                        .findFirst().orElse("unknown");
                row("DIAG", failure.getClass().getName(), location);
            }
        });
    }

    public static void main(String[] args) throws Exception {
        if (Runtime.version().feature() != 21 || args.length < 2) {
            throw new IllegalArgumentException("Expected JDK 21, TSV path and test classes");
        }
        var request = LauncherDiscoveryRequestBuilder.request();
        for (int i = 1; i < args.length; ++i) {
            request.selectors(DiscoverySelectors.selectClass(args[i]));
        }
        var listener = new SummaryGeneratingListener();
        try (var out = Files.newBufferedWriter(Path.of(args[0]), StandardCharsets.UTF_8,
                 StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
            var reporter = new OfflineSuite(out);
            LauncherFactory.create().execute(request.build(), listener, reporter);
            var summary = listener.getSummary();
            reporter.row("TOTAL", summary.getTestsFoundCount(), summary.getTestsStartedCount(),
                    summary.getTestsSucceededCount(), summary.getTestsFailedCount(),
                    summary.getTestsSkippedCount(), summary.getTestsAbortedCount(),
                    summary.getContainersFailedCount(), summary.getContainersSkippedCount(),
                    summary.getContainersAbortedCount());
        }
        // Embedded servers in Spring's test context cache keep non-daemon threads alive.
        // The report is closed; normal JVM shutdown now runs the Spring cleanup hooks.
        // The parent verifier decides success from every JUnit event and the totals.
        System.exit(0);
    }
}
