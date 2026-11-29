package io.github.nbauma109.staticanalysis;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import org.junit.Test;
import org.sonarsource.sonarlint.core.commons.log.LogOutput.Level;

public class AnalysisLogOutputTest {

    @Test
    public void warningsDoNotInvalidateAnalysis() throws IOException {
        List<String> messages = new ArrayList<>();
        AnalysisLogOutput output = new AnalysisLogOutput((message, level, stacktrace) -> messages.add(message));

        output.log("Warning", Level.WARN, null);
        output.checkForErrors();

        assertEquals(List.of("Warning"), messages);
    }

    @Test
    public void sensorErrorsInvalidateAnalysisEvenAfterFurtherMessages() {
        List<String> messages = new ArrayList<>();
        AnalysisLogOutput output = new AnalysisLogOutput((message, level, stacktrace) -> messages.add(message));

        output.log("Error executing sensor: 'JavaSensor'", Level.ERROR, "java.lang.OutOfMemoryError");
        output.log("Analysis continued", Level.INFO, null);

        IOException exception = assertThrows(IOException.class, output::checkForErrors);
        assertTrue(exception.getMessage().contains("findings may be incomplete"));
        assertEquals(List.of("Error executing sensor: 'JavaSensor'", "Analysis continued"), messages);
    }
}
