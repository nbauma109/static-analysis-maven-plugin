package io.github.nbauma109.staticanalysis;

import java.io.IOException;
import java.util.concurrent.atomic.AtomicBoolean;
import org.sonarsource.sonarlint.core.commons.log.LogOutput;

final class AnalysisLogOutput implements LogOutput {

    private final LogOutput delegate;
    private final AtomicBoolean failed = new AtomicBoolean();

    AnalysisLogOutput(LogOutput delegate) {
        this.delegate = delegate;
    }

    @Override
    public void log(String message, Level level, String stacktrace) {
        if (level == Level.ERROR) {
            failed.set(true);
        }
        delegate.log(message, level, stacktrace);
    }

    void checkForErrors() throws IOException {
        if (failed.get()) {
            throw new IOException("Sonar analysis reported an execution error. "
                    + "The findings may be incomplete; see the analyzer log.");
        }
    }
}
