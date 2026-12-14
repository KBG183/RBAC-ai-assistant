package com.enterprise.assistant.eval;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RagEvaluationCliTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @TempDir
    Path tempDir;

    @Test
    void runsThirtyCaseDatasetAndWritesJsonAndMarkdownReports() throws Exception {
        Path outJson = tempDir.resolve("nested/report.json");
        Path outMd = tempDir.resolve("nested/report.md");
        ByteArrayOutputStream outBuf = new ByteArrayOutputStream();
        ByteArrayOutputStream errBuf = new ByteArrayOutputStream();

        int exit = new RagEvaluationCli().run(
                new String[] {
                        "--output-json=" + outJson,
                        "--output-md=" + outMd
                },
                new PrintStream(outBuf, true, StandardCharsets.UTF_8),
                new PrintStream(errBuf, true, StandardCharsets.UTF_8));

        assertEquals(RagEvaluationCli.EXIT_PASS, exit, errBuf.toString(StandardCharsets.UTF_8));
        assertTrue(Files.exists(outJson));
        assertTrue(Files.exists(outMd));

        JsonNode root = MAPPER.readTree(Files.readString(outJson, StandardCharsets.UTF_8));
        assertEquals(RagEvaluationCli.MODE_IN_MEMORY_RBAC, root.get("mode").asText());
        assertFalse(root.get("productionRepositoryVerified").asBoolean());
        assertEquals(30, root.get("summary").get("totalCases").asInt());
        assertEquals(30, root.get("summary").get("passedCases").asInt());
        assertEquals(100.0, root.get("summary").get("unauthorizedBlockRatePercent").asDouble());
        assertEquals(100.0, root.get("summary").get("citationAccuracyPercent").asDouble());

        String md = Files.readString(outMd, StandardCharsets.UTF_8);
        assertTrue(md.contains("# RAG Evaluation Report"));
        assertTrue(md.contains("in-memory-rbac"));
    }

    @Test
    void failsClosedOnUnsupportedModeUnknownFlagInvalidBooleanAndSameOutputPath() {
        RagEvaluationCli cli = new RagEvaluationCli();
        Path samePath = tempDir.resolve("same.out");

        assertExitInvalid(cli, new String[] {"--mode=live-db"});
        assertExitInvalid(cli, new String[] {"--unknown=1"});
        assertExitInvalid(cli, new String[] {"--fail-on-threshold=maybe"});
        assertExitInvalid(cli, new String[] {"--threshold-unauthorized=105"});
        assertExitInvalid(cli, new String[] {"--output-json=" + samePath, "--output-md=" + samePath});
        assertExitInvalid(cli, new String[] {"--output-json=build.gradle"});
        assertExitInvalid(cli, new String[] {"--output-md=build/reports/../build.gradle"});
    }

    @Test
    void failsClosedWhenDatasetDoesNotContainThirtyBalancedCases() throws Exception {
        Path smallDataset = tempDir.resolve("small.json");
        Files.writeString(smallDataset, """
                {
                  "version": "1.0",
                  "cases": [
                    {
                      "id": "DEPT-01",
                      "category": "DEPT_ISOLATION",
                      "query": "test",
                      "topK": 5,
                      "user": { "userId": 1, "username": "u1", "deptCode": "ENG", "roleLevel": 10 },
                      "candidateChunks": [],
                      "expected": { "authorized": false, "documentTitle": null, "pageNumber": null, "chunkId": null, "minCitations": 0 }
                    }
                  ]
                }
                """, StandardCharsets.UTF_8);

        int exit = new RagEvaluationCli().run(
                new String[] {
                        "--dataset=" + smallDataset,
                        "--output-json=" + tempDir.resolve("r.json"),
                        "--output-md=" + tempDir.resolve("r.md")
                },
                new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8),
                new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8));

        assertEquals(RagEvaluationCli.EXIT_INVALID_ARGS, exit);
    }

    @Test
    void rejectsOutputPathCollidingWithInputDatasetFile() throws Exception {
        Path datasetFile = tempDir.resolve("dataset.json");
        Files.writeString(datasetFile, "{}", StandardCharsets.UTF_8);
        assertExitInvalid(new RagEvaluationCli(), new String[] {
                "--dataset=" + datasetFile,
                "--output-json=" + datasetFile,
                "--output-md=" + tempDir.resolve("report.md")
        });
    }

    @Test
    void returnsThresholdFailureExitCodeWhenRunnerReportsLeakage() {
        RagEvaluationCli cli = new RagEvaluationCli();
        RagQueryExecutor leakyExecutor = (request, principal, evalCase) ->
                new com.enterprise.assistant.rag.RagQueryResponse("Leaked answer", List.of());

        int exit = cli.run(
                new String[] {
                        "--output-json=" + tempDir.resolve("fail.json"),
                        "--output-md=" + tempDir.resolve("fail.md")
                },
                new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8),
                new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8),
                leakyExecutor);

        assertEquals(RagEvaluationCli.EXIT_THRESHOLD_FAILED, exit);
    }

    private static void assertExitInvalid(RagEvaluationCli cli, String[] args) {
        int exit = cli.run(
                args,
                new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8),
                new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8));
        assertEquals(RagEvaluationCli.EXIT_INVALID_ARGS, exit);
    }
}
