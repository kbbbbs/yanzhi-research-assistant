package com.cupk.research.core;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.SocketTimeoutException;
import java.time.Duration;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** Bounds response-body reads after HttpClient has delivered the response headers. */
final class ResearchDownloadStream extends FilterInputStream {
    private static final ScheduledThreadPoolExecutor DEADLINES;
    static {
        DEADLINES = new ScheduledThreadPoolExecutor(1, operation -> {
            var thread = new Thread(operation, "research-download-deadline");
            thread.setDaemon(true);
            return thread;
        });
        DEADLINES.setRemoveOnCancelPolicy(true);
    }

    private final ScheduledFuture<?> deadline;
    private final String timeoutMessage;
    private volatile boolean expired;

    ResearchDownloadStream(InputStream input, Duration remaining) {
        this(input, remaining, "开放全文下载超时，请重试或上传原件");
    }

    ResearchDownloadStream(InputStream input, Duration remaining, String timeoutMessage) {
        super(input);
        this.timeoutMessage = timeoutMessage;
        deadline = DEADLINES.schedule(this::expire, Math.max(1, remaining.toNanos()), TimeUnit.NANOSECONDS);
    }

    private void expire() {
        expired = true;
        try { in.close(); }
        catch (IOException ignored) { /* The reader reports the deadline failure. */ }
    }

    private void checkDeadline() throws SocketTimeoutException {
        if (expired) throw new SocketTimeoutException(timeoutMessage);
    }

    @Override public int read() throws IOException {
        checkDeadline();
        try {
            int value = in.read();
            checkDeadline();
            return value;
        } catch (IOException failure) { checkDeadline(); throw failure; }
    }

    @Override public int read(byte[] buffer, int offset, int length) throws IOException {
        checkDeadline();
        try {
            int count = in.read(buffer, offset, length);
            checkDeadline();
            return count;
        } catch (IOException failure) { checkDeadline(); throw failure; }
    }

    @Override public void close() throws IOException {
        deadline.cancel(false);
        in.close();
    }
}
