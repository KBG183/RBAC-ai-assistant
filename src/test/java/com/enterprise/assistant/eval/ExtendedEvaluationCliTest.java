package com.enterprise.assistant.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ExtendedEvaluationCliTest {

    @TempDir
    Path tempDir;

    @Test
    void generatesUnifiedFiftyCaseJsonAndMarkdownReportsWithHonestFlags() throws Exception {
        Path outJson = tempDir.resolve("extended_eval_report.json");
        Path outMd = tempDir.resolve("extended_eval_report.md");

        ByteArrayOutputStream outBuf = new ByteArrayOutputStream();
        ByteArrayOutputStream errBuf = new ByteArrayOutputStream();
        ExtendedEvaluationCli cli = new ExtendedEvaluationCli();

        int exit = cli.run(
                new String[] {
                        "--output-json=" + outJson,
                        "--output-md=" + outMd
                },
                new PrintStream(outBuf, true, StandardCharsets.UTF_8),
                new PrintStream(errBuf, true, StandardCharsets.UTF_8),
                tempDir);

        assertEquals(0, exit, errBuf.toString(StandardCharsets.UTF_8));
        assertTrue(Files.isRegularFile(outJson));
        assertTrue(Files.isRegularFile(outMd));

        String json = Files.readString(outJson, StandardCharsets.UTF_8);
        String md = Files.readString(outMd, StandardCharsets.UTF_8);
        assertTrue(json.contains("\"executionMode\" : \"in-memory-rbac-tool\""));
        assertTrue(json.contains("\"productionRepositoryVerified\" : false"));
        assertTrue(json.contains("\"liveChatVerified\" : false"));
        assertTrue(json.contains("\"livePgvectorVerified\" : false"));
        assertTrue(json.contains("\"liveOllamaVerified\" : false"));
        assertTrue(json.contains("\"totalCases\" : 50"));
        assertTrue(md.contains("| productionRepositoryVerified | false |"));
        assertTrue(md.contains("| liveChatVerified | false |"));
        assertTrue(md.contains("| Total Cases | 50 |"));
    }

    @Test
    void rejectsOutputPathOutsideAllowedRoots() {
        ByteArrayOutputStream outBuf = new ByteArrayOutputStream();
        ByteArrayOutputStream errBuf = new ByteArrayOutputStream();
        ExtendedEvaluationCli cli = new ExtendedEvaluationCli();

        int exit = cli.run(
                new String[] {"--output-json=../../escape.json"},
                new PrintStream(outBuf, true, StandardCharsets.UTF_8),
                new PrintStream(errBuf, true, StandardCharsets.UTF_8));

        assertEquals(ExtendedEvaluationCli.EXIT_INVALID_ARGS, exit);
    }

    @Test
    void rejectsUnknownCliFlag() {
        ByteArrayOutputStream outBuf = new ByteArrayOutputStream();
        ByteArrayOutputStream errBuf = new ByteArrayOutputStream();
        ExtendedEvaluationCli cli = new ExtendedEvaluationCli();

        int exit = cli.run(
                new String[] {"--unknown-flag=true"},
                new PrintStream(outBuf, true, StandardCharsets.UTF_8),
                new PrintStream(errBuf, true, StandardCharsets.UTF_8));

        assertEquals(ExtendedEvaluationCli.EXIT_INVALID_ARGS, exit);
    }

    @Test
    void rejectsIdenticalJsonAndMarkdownOutputPaths() {
        Path samePath = tempDir.resolve("report.out");
        ByteArrayOutputStream outBuf = new ByteArrayOutputStream();
        ByteArrayOutputStream errBuf = new ByteArrayOutputStream();
        ExtendedEvaluationCli cli = new ExtendedEvaluationCli();

        int exit = cli.run(
                new String[] {"--output-json=" + samePath, "--output-md=" + samePath},
                new PrintStream(outBuf, true, StandardCharsets.UTF_8),
                new PrintStream(errBuf, true, StandardCharsets.UTF_8),
                tempDir);

        assertEquals(ExtendedEvaluationCli.EXIT_INVALID_ARGS, exit);
    }

    @Test
    void rejectsTempDirOutputInProductionMode() {
        Path outJson = tempDir.resolve("extended_eval_report.json");
        ByteArrayOutputStream outBuf = new ByteArrayOutputStream();
        ByteArrayOutputStream errBuf = new ByteArrayOutputStream();
        ExtendedEvaluationCli cli = new ExtendedEvaluationCli();

        int exit = cli.run(
                new String[] {"--output-json=" + outJson},
                new PrintStream(outBuf, true, StandardCharsets.UTF_8),
                new PrintStream(errBuf, true, StandardCharsets.UTF_8));

        assertEquals(ExtendedEvaluationCli.EXIT_INVALID_ARGS, exit);
    }
}
