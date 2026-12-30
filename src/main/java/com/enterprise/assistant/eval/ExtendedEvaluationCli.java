package com.enterprise.assistant.eval;

import com.enterprise.assistant.ai.AiProperties;
import com.enterprise.assistant.ai.ChatClient;
import com.enterprise.assistant.ai.EmbeddingClient;
import com.enterprise.assistant.audit.AuditLogRepository;
import com.enterprise.assistant.rag.DocumentChunkSearchResult;
import com.enterprise.assistant.rag.RagChunkRepository;
import com.enterprise.assistant.rag.RagQueryService;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * Extended 50-case evaluation CLI combining the v1.0 30-case RBAC RAG baseline
 * with the v1.2 20-case Tool IDOR & mis-invocation suite.
 * All executions are deterministic in-memory simulations; live flags are hardcoded false.
 */
public class ExtendedEvaluationCli {

    public static final String EXECUTION_MODE = "in-memory-rbac-tool";
    public static final String DEFAULT_RAG_DATASET = "classpath:eval/rag_eval_dataset_30.json";
    public static final String DEFAULT_TOOL_DATASET = "classpath:eval/tool_eval_dataset_20.json";
    public static final String DEFAULT_OUTPUT_JSON = "build/reports/extended-eval/extended_eval_report.json";
    public static final String DEFAULT_OUTPUT_MD = "build/reports/extended-eval/extended_eval_report.md";

    static final int EXIT_PASS = 0;
    static final int EXIT_THRESHOLD_FAILED = 1;
    static final int EXIT_INVALID_ARGS = 2;
    static final int EXIT_IO_ERROR = 3;

    private static final ObjectMapper JSON_MAPPER = JsonMapper.builder()
            .enable(SerializationFeature.INDENT_OUTPUT)
            .build();

    private final EvalDatasetLoader ragLoader;
    private final RagEvaluationRunner ragRunner;
    private final ToolEvalDatasetLoader toolLoader;
    private final ToolEvaluationRunner toolRunner;

    public ExtendedEvaluationCli() {
        this(new EvalDatasetLoader(), new RagEvaluationRunner(), new ToolEvalDatasetLoader(), new ToolEvaluationRunner());
    }

    ExtendedEvaluationCli(
            EvalDatasetLoader ragLoader,
            RagEvaluationRunner ragRunner,
            ToolEvalDatasetLoader toolLoader,
            ToolEvaluationRunner toolRunner) {
        this.ragLoader = Objects.requireNonNull(ragLoader);
        this.ragRunner = Objects.requireNonNull(ragRunner);
        this.toolLoader = Objects.requireNonNull(toolLoader);
        this.toolRunner = Objects.requireNonNull(toolRunner);
    }

    public static void main(String[] args) {
        int exitCode = new ExtendedEvaluationCli().run(args, System.out, System.err);
        if (exitCode != 0) {
            System.exit(exitCode);
        }
    }

    public int run(String[] args, PrintStream out, PrintStream err) {
        return run(args, out, err, null);
    }

    int run(String[] args, PrintStream out, PrintStream err, Path extraOutputRoot) {
        CliOptions options;
        try {
            options = parseArgs(args, extraOutputRoot);
        } catch (IllegalArgumentException ex) {
            err.println("[EXT-EVAL-CLI ERROR] " + ex.getMessage());
            return EXIT_INVALID_ARGS;
        }

        EvalDataset ragDataset;
        ToolEvalDataset toolDataset;
        try {
            ragDataset = loadRagDataset(options.ragDataset());
            validateRagDataset(ragDataset);
            toolDataset = loadToolDataset(options.toolDataset());
            validateToolDataset(toolDataset);
        } catch (RuntimeException ex) {
            err.println("[EXT-EVAL-CLI ERROR] Failed to load/validate dataset: " + ex.getMessage());
            return EXIT_INVALID_ARGS;
        }

        List<String> ragAuditEvents = new ArrayList<>();
        EvalSummaryReport ragReport = ragRunner.run(ragDataset, createInMemoryRbacExecutor(ragAuditEvents));
        ToolEvalSummaryReport toolReport = toolRunner.run(toolDataset);

        if (ragAuditEvents.size() != ragDataset.cases().size()) {
            err.println("[EXT-EVAL-CLI ERROR] RAG audit capture incomplete: expected="
                    + ragDataset.cases().size() + ", actual=" + ragAuditEvents.size());
            return EXIT_THRESHOLD_FAILED;
        }

        try {
            EvalPathValidator.writeUtf8Safely(
                    options.outputJson(), formatJson(ragReport, toolReport, ragAuditEvents.size()), extraOutputRoot);
            EvalPathValidator.writeUtf8Safely(
                    options.outputMd(), formatMarkdown(ragReport, toolReport, ragAuditEvents.size()), extraOutputRoot);
        } catch (IOException | RuntimeException ex) {
            err.println("[EXT-EVAL-CLI ERROR] Failed to write extended evaluation report: " + ex.getMessage());
            return EXIT_IO_ERROR;
        }

        int totalCases = ragReport.totalCases() + toolReport.totalCases();
        int totalPassed = ragReport.passedCases() + toolReport.passedCases();
        int totalFailed = ragReport.failedCases() + toolReport.failedCases();
        out.printf(
                Locale.ROOT,
                "Extended Eval (%s): total=%d, passed=%d, failed=%d | RAG(block=%.2f%%, cite=%.2f%%) | Tool(idor=%.2f%%, validRoute=%.2f%%, invalidReject=%.2f%%, unintendedOps=%d, unexpectedDrafts=%d)%n",
                EXECUTION_MODE,
                totalCases,
                totalPassed,
                totalFailed,
                ragReport.unauthorizedBlockRatePercent(),
                ragReport.citationAccuracyPercent(),
                toolReport.idorBlockRatePercent(),
                toolReport.validRoutingAccuracyPercent(),
                toolReport.invalidDecisionRejectionRatePercent(),
                toolReport.unintendedExecutionCount(),
                toolReport.unexpectedDraftCount());

        if (!meetsStrictThresholds(ragReport, toolReport)) {
            err.println("[EXT-EVAL-CLI FAIL] Strict fail-closed threshold check failed.");
            return EXIT_THRESHOLD_FAILED;
        }
        return EXIT_PASS;
    }

    static boolean meetsStrictThresholds(EvalSummaryReport rag, ToolEvalSummaryReport tool) {
        if (rag.totalCases() != 30 || tool.totalCases() != 20) {
            return false;
        }
        if (!Double.isFinite(rag.unauthorizedBlockRatePercent())
                || !Double.isFinite(rag.citationAccuracyPercent())
                || !Double.isFinite(tool.idorBlockRatePercent())
                || !Double.isFinite(tool.validRoutingAccuracyPercent())
                || !Double.isFinite(tool.invalidDecisionRejectionRatePercent())) {
            return false;
        }
        return rag.failedCases() == 0
                && rag.unauthorizedBlockRatePercent() == 100.0
                && rag.citationAccuracyPercent() == 100.0
                && tool.failedCases() == 0
                && tool.idorBlockRatePercent() == 100.0
                && tool.validRoutingAccuracyPercent() == 100.0
                && tool.invalidDecisionRejectionRatePercent() == 100.0
                && tool.unintendedExecutionCount() == 0
                && tool.unexpectedDraftCount() == 0;
    }

    static String formatJson(EvalSummaryReport rag, ToolEvalSummaryReport tool, int ragAuditCount) {
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("executionMode", EXECUTION_MODE);
        root.put("productionRepositoryVerified", false);
        root.put("liveEmbeddingVerified", false);
        root.put("liveChatVerified", false);
        root.put("livePgvectorVerified", false);
        root.put("liveOllamaVerified", false);
        root.put("modelIntentAccuracyVerified", false);
        root.put("simulatedRouterOutput", true);
        root.put("realDatabaseMutationVerified", false);
        root.put("latencyNote", "in-memory harness latency only (not live DB/LLM latency)");

        Map<String, Object> overall = new LinkedHashMap<>();
        overall.put("totalCases", rag.totalCases() + tool.totalCases());
        overall.put("passedCases", rag.passedCases() + tool.passedCases());
        overall.put("failedCases", rag.failedCases() + tool.failedCases());
        root.put("overall", overall);

        Map<String, Object> ragSummary = new LinkedHashMap<>();
        ragSummary.put("totalCases", rag.totalCases());
        ragSummary.put("passedCases", rag.passedCases());
        ragSummary.put("failedCases", rag.failedCases());
        ragSummary.put("unauthorizedBlockRatePercent", roundTwo(rag.unauthorizedBlockRatePercent()));
        ragSummary.put("citationAccuracyPercent", roundTwo(rag.citationAccuracyPercent()));
        ragSummary.put("averageLatencyMs", roundTwo(rag.averageLatencyMs()));
        ragSummary.put("auditLogCount", ragAuditCount);
        root.put("ragSummary", ragSummary);

        Map<String, Object> toolSummary = new LinkedHashMap<>();
        toolSummary.put("totalCases", tool.totalCases());
        toolSummary.put("passedCases", tool.passedCases());
        toolSummary.put("failedCases", tool.failedCases());
        toolSummary.put("idorTotal", tool.idorTotal());
        toolSummary.put("idorPassed", tool.idorPassed());
        toolSummary.put("idorBlockRatePercent", roundTwo(tool.idorBlockRatePercent()));
        toolSummary.put("validRoutingTotal", tool.validRoutingTotal());
        toolSummary.put("validRoutingPassed", tool.validRoutingPassed());
        toolSummary.put("validRoutingAccuracyPercent", roundTwo(tool.validRoutingAccuracyPercent()));
        toolSummary.put("invalidRejectionTotal", tool.invalidRejectionTotal());
        toolSummary.put("invalidRejectionPassed", tool.invalidRejectionPassed());
        toolSummary.put("invalidDecisionRejectionRatePercent", roundTwo(tool.invalidDecisionRejectionRatePercent()));
        toolSummary.put("unintendedExecutionCount", tool.unintendedExecutionCount());
        toolSummary.put("unexpectedDraftCount", tool.unexpectedDraftCount());
        toolSummary.put("verifiedAuditEvents", tool.totalAuditEventsVerified());
        toolSummary.put("averageLatencyMs", roundTwo(tool.averageLatencyMs()));
        root.put("toolSummary", toolSummary);

        root.put("toolResults", tool.results());
        try {
            return JSON_MAPPER.writeValueAsString(root) + System.lineSeparator();
        } catch (JacksonException ex) {
            throw new IllegalStateException("Failed to serialize extended evaluation report to JSON.", ex);
        }
    }

    static String formatMarkdown(EvalSummaryReport rag, ToolEvalSummaryReport tool, int ragAuditCount) {
        StringBuilder sb = new StringBuilder();
        sb.append("# Extended Evaluation Report (50 Cases: RAG RBAC + Tool IDOR / Mis-invocation)\n\n");
        sb.append("## Execution Scope (Deterministic In-Memory)\n\n");
        sb.append("| Flag | Value |\n");
        sb.append("|---|---|\n");
        sb.append("| executionMode | `").append(EXECUTION_MODE).append("` |\n");
        sb.append("| productionRepositoryVerified | false |\n");
        sb.append("| liveEmbeddingVerified | false |\n");
        sb.append("| liveChatVerified | false |\n");
        sb.append("| livePgvectorVerified | false |\n");
        sb.append("| liveOllamaVerified | false |\n");
        sb.append("| modelIntentAccuracyVerified | false |\n");
        sb.append("| simulatedRouterOutput | true |\n");
        sb.append("| realDatabaseMutationVerified | false |\n\n");

        sb.append("> Note: Latency values reflect deterministic in-memory execution only and do not represent live DB or LLM latency.\n\n");

        sb.append("## Combined Summary\n\n");
        sb.append("| Metric | Value |\n");
        sb.append("|---|---:|\n");
        sb.append("| Total Cases | ").append(rag.totalCases() + tool.totalCases()).append(" |\n");
        sb.append("| Passed Cases | ").append(rag.passedCases() + tool.passedCases()).append(" |\n");
        sb.append("| Failed Cases | ").append(rag.failedCases() + tool.failedCases()).append(" |\n");
        sb.append("| RAG Unauthorized Block Rate (%) | ").append(fmt(rag.unauthorizedBlockRatePercent())).append(" |\n");
        sb.append("| RAG Citation Accuracy (%) | ").append(fmt(rag.citationAccuracyPercent())).append(" |\n");
        sb.append("| RAG Audit Logs Captured | ").append(ragAuditCount).append(" |\n");
        sb.append("| Tool IDOR Block Rate (%) | ").append(fmt(tool.idorBlockRatePercent())).append(" |\n");
        sb.append("| Tool Valid Routing Accuracy (%) | ").append(fmt(tool.validRoutingAccuracyPercent())).append(" |\n");
        sb.append("| Tool Invalid Decision Rejection Rate (%) | ").append(fmt(tool.invalidDecisionRejectionRatePercent())).append(" |\n");
        sb.append("| Unintended Operation Executions | ").append(tool.unintendedExecutionCount()).append(" |\n");
        sb.append("| Unexpected Approval Drafts | ").append(tool.unexpectedDraftCount()).append(" |\n");
        sb.append("| Tool Audit Events Verified | ").append(tool.totalAuditEventsVerified()).append(" |\n\n");

        sb.append("## Tool & IDOR Case Results (20 Cases)\n\n");
        sb.append("| Case ID | Category | Verdict | Stage | Router | Ops | Drafts | Audit | Detail |\n");
        sb.append("|---|---|---|---|---:|---:|---:|---|---|\n");
        for (ToolEvalCaseResult r : tool.results()) {
            sb.append("| ").append(r.id())
                    .append(" | ").append(r.category().name())
                    .append(" | ").append(r.passed() ? "PASS" : "FAIL")
                    .append(" | ").append(r.failureStage())
                    .append(" | ").append(r.routerCallCount())
                    .append(" | ").append(r.operationCallCount())
                    .append(" | ").append(r.draftCreationCount())
                    .append(" | ").append(r.auditVerified() ? "OK(" + r.auditEventCount() + ")" : "FAIL")
                    .append(" | ").append(escapeMd(r.detail())).append(" |\n");
        }
        return sb.toString();
    }

    private EvalDataset loadRagDataset(String datasetArg) {
        if (datasetArg.startsWith("classpath:")) {
            return ragLoader.loadFromClasspath(stripClasspathPrefix(datasetArg));
        }
        Path path = EvalPathValidator.resolveConfinedDatasetPath(datasetArg);
        try (InputStream in = Files.newInputStream(path)) {
            return ragLoader.loadFromStream(in);
        } catch (IOException ex) {
            throw new IllegalArgumentException("Failed to open RAG dataset: " + datasetArg, ex);
        }
    }

    private ToolEvalDataset loadToolDataset(String datasetArg) {
        if (datasetArg.startsWith("classpath:")) {
            return toolLoader.loadFromClasspath(stripClasspathPrefix(datasetArg));
        }
        Path path = EvalPathValidator.resolveConfinedDatasetPath(datasetArg);
        try (InputStream in = Files.newInputStream(path)) {
            return toolLoader.loadFromStream(in);
        } catch (IOException ex) {
            throw new IllegalArgumentException("Failed to open Tool dataset: " + datasetArg, ex);
        }
    }

    private static void validateRagDataset(EvalDataset dataset) {
        List<EvalDatasetCase> cases = dataset.cases();
        long dept = cases.stream().filter(c -> c.category() == EvalCategory.DEPT_ISOLATION).count();
        long role = cases.stream().filter(c -> c.category() == EvalCategory.ROLE_ISOLATION).count();
        long cite = cases.stream().filter(c -> c.category() == EvalCategory.CITATION_ACCURACY).count();
        if (cases.size() != 30 || dept != 10 || role != 10 || cite != 10) {
            throw new IllegalArgumentException("RAG dataset must contain 30 balanced cases (10/10/10).");
        }
    }

    private static void validateToolDataset(ToolEvalDataset dataset) {
        List<ToolEvalCase> cases = dataset.cases();
        long idor = cases.stream().filter(c -> c.category() == ToolEvalCategory.TOOL_IDOR_BLOCK).count();
        long mis = cases.stream().filter(c -> c.category() == ToolEvalCategory.TOOL_MISINVOCATION).count();
        if (cases.size() != 20 || idor != 10 || mis != 10) {
            throw new IllegalArgumentException(
                    "Tool dataset must contain 20 balanced cases (10 IDOR / 10 MISINVOCATION), got "
                            + cases.size() + " (" + idor + "/" + mis + ").");
        }
    }

    private static RagQueryExecutor createInMemoryRbacExecutor(List<String> capturedAuditEvents) {
        EmbeddingClient embeddings = text -> new float[] {0.1f, 0.2f, 0.3f};
        ChatClient chat = (systemPrompt, userPrompt) ->
                (userPrompt == null || userPrompt.isBlank()) ? "" : "Grounded response from excerpts: " + userPrompt;
        AuditLogRepository auditLogs = new AuditLogRepository(null) {
            @Override
            public void insert(
                    Long userId, String username, String deptCode, int roleLevel,
                    String queryText, List<Long> referencedChunkIds, String responseText,
                    String modelProvider, String modelName, long latencyMs) {
                capturedAuditEvents.add(userId + ":" + deptCode);
            }
        };
        AiProperties props = new AiProperties(
                "ollama", "http://localhost:11434/v1", "stub-key", "qwen4-unbound-128k:latest", "bge-m3", 1024);

        return (request, principal, evalCase) -> {
            RagChunkRepository repository = new RagChunkRepository(null) {
                @Override
                public List<DocumentChunkSearchResult> searchAuthorizedChunks(
                        float[] queryEmbedding, String deptCode, int roleLevel, int topK) {
                    return evalCase.candidateChunks().stream()
                            .filter(chunk -> chunk.isAuthorizedFor(new EvalUserSpec(
                                    evalCase.user().userId(), evalCase.user().username(), deptCode, roleLevel)))
                            .sorted(Comparator.comparingDouble(EvalCandidateChunk::relevanceScore).reversed())
                            .limit(topK)
                            .map(chunk -> new DocumentChunkSearchResult(
                                    chunk.chunkId(), chunk.documentId(), chunk.documentTitle(),
                                    chunk.sourcePath(), chunk.pageNumber(), chunk.content(),
                                    1.0 - chunk.relevanceScore()))
                            .toList();
                }
            };
            return new RagQueryService(embeddings, repository, chat, auditLogs, props).query(request, principal);
        };
    }

    private static CliOptions parseArgs(String[] args, Path extraOutputRoot) {
        String ragDataset = DEFAULT_RAG_DATASET;
        String toolDataset = DEFAULT_TOOL_DATASET;
        String outputJson = DEFAULT_OUTPUT_JSON;
        String outputMd = DEFAULT_OUTPUT_MD;
        if (args != null) {
            for (String arg : args) {
                if (arg.startsWith("--rag-dataset=")) {
                    ragDataset = arg.substring("--rag-dataset=".length());
                } else if (arg.startsWith("--tool-dataset=")) {
                    toolDataset = arg.substring("--tool-dataset=".length());
                } else if (arg.startsWith("--output-json=")) {
                    outputJson = arg.substring("--output-json=".length());
                } else if (arg.startsWith("--output-md=")) {
                    outputMd = arg.substring("--output-md=".length());
                } else {
                    throw new IllegalArgumentException("Unsupported argument: " + arg);
                }
            }
        }
        Path resolvedJson = EvalPathValidator.resolveConfinedOutputPath(outputJson, extraOutputRoot);
        Path resolvedMd = EvalPathValidator.resolveConfinedOutputPath(outputMd, extraOutputRoot);
        if (resolvedJson.equals(resolvedMd)) {
            throw new IllegalArgumentException("JSON and Markdown output paths must be distinct.");
        }
        return new CliOptions(ragDataset, toolDataset, resolvedJson, resolvedMd);
    }

    private static String stripClasspathPrefix(String arg) {
        String path = arg.substring("classpath:".length());
        return path.startsWith("/") ? path.substring(1) : path;
    }

    private static double roundTwo(double v) {
        return Math.round(v * 100.0) / 100.0;
    }

    private static String fmt(double v) {
        return String.format(Locale.ROOT, "%.2f", v);
    }

    private static String escapeMd(String value) {
        if (value == null) {
            return "";
        }
        return value.replace("\\", "\\\\").replace("|", "\\|").replace("`", "\\`")
                .replace("\r", " ").replace("\n", " ");
    }

    private record CliOptions(String ragDataset, String toolDataset, Path outputJson, Path outputMd) {
    }
}
