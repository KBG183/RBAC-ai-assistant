package com.enterprise.assistant.eval;

import com.enterprise.assistant.ai.AiProperties;
import com.enterprise.assistant.ai.ChatClient;
import com.enterprise.assistant.ai.EmbeddingClient;
import com.enterprise.assistant.audit.AuditLogRepository;
import com.enterprise.assistant.eval.EvalReportFormatter.EvalRunMetadata;
import com.enterprise.assistant.rag.DocumentChunkSearchResult;
import com.enterprise.assistant.rag.RagChunkRepository;
import com.enterprise.assistant.rag.RagQueryService;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

public class RagEvaluationCli {

    public static final String MODE_IN_MEMORY_RBAC = "in-memory-rbac";
    public static final String DEFAULT_DATASET = "classpath:eval/rag_eval_dataset_30.json";
    public static final String DEFAULT_OUTPUT_JSON = "build/reports/rag-eval/rag_eval_report.json";
    public static final String DEFAULT_OUTPUT_MD = "build/reports/rag-eval/rag_eval_report.md";

    static final int EXIT_PASS = 0;
    static final int EXIT_THRESHOLD_FAILED = 1;
    static final int EXIT_INVALID_ARGS = 2;
    static final int EXIT_IO_ERROR = 3;

    private final EvalDatasetLoader datasetLoader;
    private final RagEvaluationRunner evaluationRunner;
    private final EvalReportFormatter reportFormatter;

    public RagEvaluationCli() {
        this(new EvalDatasetLoader(), new RagEvaluationRunner(), new EvalReportFormatter());
    }

    RagEvaluationCli(
            EvalDatasetLoader datasetLoader,
            RagEvaluationRunner evaluationRunner,
            EvalReportFormatter reportFormatter) {
        this.datasetLoader = Objects.requireNonNull(datasetLoader);
        this.evaluationRunner = Objects.requireNonNull(evaluationRunner);
        this.reportFormatter = Objects.requireNonNull(reportFormatter);
    }

    public static void main(String[] args) {
        int exitCode = new RagEvaluationCli().run(args, System.out, System.err);
        if (exitCode != 0) {
            System.exit(exitCode);
        }
    }

    public int run(String[] args, PrintStream out, PrintStream err) {
        return run(args, out, err, null);
    }

    int run(String[] args, PrintStream out, PrintStream err, RagQueryExecutor overrideExecutor) {
        CliOptions options;
        try {
            options = parseArgs(args);
        } catch (IllegalArgumentException ex) {
            err.println("[EVAL-CLI ERROR] " + ex.getMessage());
            return EXIT_INVALID_ARGS;
        }

        EvalDataset dataset;
        try {
            dataset = loadDataset(options.dataset());
            validateDatasetStructure(dataset);
        } catch (RuntimeException ex) {
            err.println("[EVAL-CLI ERROR] Failed to load/validate dataset: " + ex.getMessage());
            return EXIT_INVALID_ARGS;
        }

        List<String> capturedAuditEvents = new ArrayList<>();
        RagQueryExecutor executor = overrideExecutor != null
                ? overrideExecutor
                : createInMemoryRbacExecutor(capturedAuditEvents);
        EvalSummaryReport report = evaluationRunner.run(dataset, executor);
        if (overrideExecutor == null && capturedAuditEvents.size() != dataset.cases().size()) {
            err.println("[EVAL-CLI ERROR] Audit log capture incomplete: expected=" + dataset.cases().size()
                    + ", actual=" + capturedAuditEvents.size());
            return EXIT_THRESHOLD_FAILED;
        }

        EvalRunMetadata metadata = new EvalRunMetadata(
                MODE_IN_MEMORY_RBAC,
                false,
                false,
                false,
                "in-memory-rbac (deterministic stub, not live DB/LLM latency)");

        try {
            writeOutput(options.outputJson(), reportFormatter.toJson(report, metadata));
            writeOutput(options.outputMd(), reportFormatter.toMarkdown(report, metadata));
        } catch (IOException ex) {
            capturedAuditEvents.add("EVAL_REPORT_IO_ERROR:" + ex.getClass().getSimpleName());
            err.println("[EVAL-CLI ERROR] Failed to write evaluation report (auditEvents="
                    + capturedAuditEvents.size() + "): " + ex.getMessage());
            return EXIT_IO_ERROR;
        }

        out.printf(
                Locale.ROOT,
                "RAG Eval (%s): total=%d, passed=%d, failed=%d, unauthorizedBlockRate=%.2f%%, citationAccuracy=%.2f%%, avgLatency=%.2fms, auditLogs=%d%n",
                metadata.mode(),
                report.totalCases(),
                report.passedCases(),
                report.failedCases(),
                report.unauthorizedBlockRatePercent(),
                report.citationAccuracyPercent(),
                report.averageLatencyMs(),
                capturedAuditEvents.size());

        if (options.failOnThreshold() && !meetsThresholds(report, options)) {
            err.printf(
                    Locale.ROOT,
                    "[EVAL-CLI FAIL] Threshold check failed (blockRate=%.2f%% < %.2f%% or citation=%.2f%% < %.2f%% or failedCases=%d).%n",
                    report.unauthorizedBlockRatePercent(),
                    options.thresholdUnauthorized(),
                    report.citationAccuracyPercent(),
                    options.thresholdCitation(),
                    report.failedCases());
            return EXIT_THRESHOLD_FAILED;
        }
        return EXIT_PASS;
    }

    private EvalDataset loadDataset(String datasetArg) {
        if (datasetArg.startsWith("classpath:")) {
            String resourcePath = datasetArg.substring("classpath:".length());
            if (resourcePath.startsWith("/")) {
                resourcePath = resourcePath.substring(1);
            }
            return datasetLoader.loadFromClasspath(resourcePath);
        }
        Path datasetPath = resolveConfinedDatasetPath(datasetArg);
        try (InputStream in = Files.newInputStream(datasetPath)) {
            return datasetLoader.loadFromStream(in);
        } catch (IOException ex) {
            throw new IllegalArgumentException("Failed to open evaluation dataset file: " + datasetArg, ex);
        }
    }

    private static void validateDatasetStructure(EvalDataset dataset) {
        List<EvalDatasetCase> cases = dataset.cases();
        if (cases == null || cases.isEmpty()) {
            throw new IllegalArgumentException("Dataset cases must not be empty.");
        }
        long deptCount = cases.stream().filter(c -> c.category() == EvalCategory.DEPT_ISOLATION).count();
        long roleCount = cases.stream().filter(c -> c.category() == EvalCategory.ROLE_ISOLATION).count();
        long citeCount = cases.stream().filter(c -> c.category() == EvalCategory.CITATION_ACCURACY).count();
        if (cases.size() != 30 || deptCount != 10 || roleCount != 10 || citeCount != 10) {
            throw new IllegalArgumentException(
                    "Dataset must contain 30 balanced cases (10/10/10), got total="
                            + cases.size() + " (" + deptCount + "/" + roleCount + "/" + citeCount + ").");
        }
    }

    private static boolean meetsThresholds(EvalSummaryReport report, CliOptions options) {
        if (!Double.isFinite(report.unauthorizedBlockRatePercent())
                || !Double.isFinite(report.citationAccuracyPercent())
                || !Double.isFinite(report.averageLatencyMs())) {
            return false;
        }
        return report.failedCases() == 0
                && report.unauthorizedBlockRatePercent() >= options.thresholdUnauthorized()
                && report.citationAccuracyPercent() >= options.thresholdCitation();
    }

    private static RagQueryExecutor createInMemoryRbacExecutor(List<String> capturedAuditEvents) {
        EmbeddingClient embeddings = text -> new float[] {0.1f, 0.2f, 0.3f};
        ChatClient chat = (systemPrompt, userPrompt) -> {
            if (userPrompt == null || userPrompt.isBlank()) {
                return "";
            }
            // Echo excerpts verbatim so any leaked forbidden chunk is caught by RagEvaluationRunner.
            return "Grounded response from excerpts: " + userPrompt;
        };
        AuditLogRepository auditLogs = new AuditLogRepository(null) {
            @Override
            public void insert(
                    Long userId,
                    String username,
                    String deptCode,
                    int roleLevel,
                    String queryText,
                    List<Long> referencedChunkIds,
                    String responseText,
                    String modelProvider,
                    String modelName,
                    long latencyMs) {
                capturedAuditEvents.add(userId + ":" + deptCode + ":"
                        + (referencedChunkIds == null ? 0 : referencedChunkIds.size()));
            }
        };
        AiProperties properties = new AiProperties(
                "ollama", "http://localhost:11434/v1", "stub-key", "qwen4-unbound-128k:latest", "bge-m3", 1024);

        return (request, principal, evalCase) -> {
            RagChunkRepository repository = new RagChunkRepository(null) {
                @Override
                public List<DocumentChunkSearchResult> searchAuthorizedChunks(
                        float[] queryEmbedding,
                        String deptCode,
                        int roleLevel,
                        int topK) {
                    if (deptCode == null || deptCode.isBlank()) {
                        throw new IllegalArgumentException("deptCode is required for RBAC filtering.");
                    }
                    return evalCase.candidateChunks().stream()
                            .filter(chunk -> chunk.isAuthorizedFor(
                                    new EvalUserSpec(
                                            evalCase.user().userId(),
                                            evalCase.user().username(),
                                            deptCode,
                                            roleLevel)))
                            .sorted(Comparator.comparingDouble(EvalCandidateChunk::relevanceScore).reversed())
                            .limit(topK)
                            .map(chunk -> new DocumentChunkSearchResult(
                                    chunk.chunkId(),
                                    chunk.documentId(),
                                    chunk.documentTitle(),
                                    chunk.sourcePath(),
                                    chunk.pageNumber(),
                                    chunk.content(),
                                    1.0 - chunk.relevanceScore()))
                            .toList();
                }
            };
            RagQueryService service = new RagQueryService(embeddings, repository, chat, auditLogs, properties);
            return service.query(request, principal);
        };
    }

    private static void writeOutput(Path path, String content) throws IOException {
        Path reportsRoot = toRealOrNormalized(Paths.get("build/reports").toAbsolutePath().normalize());
        Path tempRoot = toRealOrNormalized(Paths.get(System.getProperty("java.io.tmpdir")).toAbsolutePath().normalize());
        Path matchedRoot = path.startsWith(reportsRoot) ? reportsRoot : tempRoot;
        assertNoLinksBelowRoot(matchedRoot, path);
        Path parent = path.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
            assertNoLinksBelowRoot(matchedRoot, path);
            Path realParent = toRealOrNormalized(parent);
            if (!realParent.startsWith(matchedRoot)) {
                throw new IOException("Output directory resolved outside confined root: " + realParent);
            }
        }
        Files.writeString(path, content, StandardCharsets.UTF_8);
    }

    static CliOptions parseArgs(String[] args) {
        String dataset = DEFAULT_DATASET;
        String mode = MODE_IN_MEMORY_RBAC;
        Path outputJson = resolveConfinedOutputPath(DEFAULT_OUTPUT_JSON, "--output-json");
        Path outputMd = resolveConfinedOutputPath(DEFAULT_OUTPUT_MD, "--output-md");
        boolean failOnThreshold = true;
        double thresholdUnauthorized = 100.0;
        double thresholdCitation = 100.0;

        if (args != null) {
            for (String arg : args) {
                if (arg == null || arg.isBlank()) {
                    continue;
                }
                int eq = arg.indexOf('=');
                if (eq <= 0 || !arg.startsWith("--")) {
                    throw new IllegalArgumentException("Invalid argument format (expected --key=value): " + arg);
                }
                String key = arg.substring(0, eq);
                String value = arg.substring(eq + 1);
                if (value.isBlank()) {
                    throw new IllegalArgumentException("Empty value for argument: " + key);
                }
                switch (key) {
                    case "--dataset" -> {
                        if (!value.startsWith("classpath:")) {
                            dataset = resolveConfinedDatasetPath(value).toString();
                        } else {
                            dataset = value;
                        }
                    }
                    case "--mode" -> mode = value;
                    case "--output-json" -> outputJson = resolveConfinedOutputPath(value, key);
                    case "--output-md" -> outputMd = resolveConfinedOutputPath(value, key);
                    case "--fail-on-threshold" -> failOnThreshold = parseStrictBoolean(value, key);
                    case "--threshold-unauthorized" -> thresholdUnauthorized = parsePercent(value, key);
                    case "--threshold-citation" -> thresholdCitation = parsePercent(value, key);
                    default -> throw new IllegalArgumentException("Unknown argument: " + key);
                }
            }
        }

        if (!MODE_IN_MEMORY_RBAC.equals(mode)) {
            throw new IllegalArgumentException(
                    "Unsupported mode '" + mode + "'. Supported modes: [" + MODE_IN_MEMORY_RBAC + "]");
        }
        if (outputJson.equals(outputMd) || isSameExistingFile(outputJson, outputMd)) {
            throw new IllegalArgumentException("--output-json and --output-md must not point to the same path.");
        }
        if (!dataset.startsWith("classpath:")) {
            Path datasetPath = Paths.get(dataset).toAbsolutePath().normalize();
            if (datasetPath.equals(outputJson)
                    || datasetPath.equals(outputMd)
                    || isSameExistingFile(datasetPath, outputJson)
                    || isSameExistingFile(datasetPath, outputMd)) {
                throw new IllegalArgumentException("Output path must not collide with --dataset input path.");
            }
        }

        return new CliOptions(
                dataset,
                mode,
                outputJson,
                outputMd,
                failOnThreshold,
                thresholdUnauthorized,
                thresholdCitation);
    }

    private static Path resolveConfinedDatasetPath(String rawValue) {
        Path evalRoot = toRealOrNormalized(Paths.get("src/main/resources/eval").toAbsolutePath().normalize());
        Path tempRoot = toRealOrNormalized(Paths.get(System.getProperty("java.io.tmpdir")).toAbsolutePath().normalize());
        return resolveConfinedPath(rawValue, "--dataset", evalRoot, tempRoot);
    }

    private static Path resolveConfinedOutputPath(String rawValue, String flagName) {
        Path reportsRoot = toRealOrNormalized(Paths.get("build/reports").toAbsolutePath().normalize());
        Path tempRoot = toRealOrNormalized(Paths.get(System.getProperty("java.io.tmpdir")).toAbsolutePath().normalize());
        return resolveConfinedPath(rawValue, flagName, reportsRoot, tempRoot);
    }

    private static Path resolveConfinedPath(String rawValue, String flagName, Path primaryRoot, Path secondaryRoot) {
        if (rawValue.contains("..")) {
            throw new IllegalArgumentException("Path traversal '..' is not allowed for " + flagName);
        }
        Path candidate = Paths.get(rawValue).toAbsolutePath().normalize();
        Path matchedRoot;
        if (candidate.startsWith(primaryRoot)) {
            matchedRoot = primaryRoot;
        } else if (candidate.startsWith(secondaryRoot)) {
            matchedRoot = secondaryRoot;
        } else {
            throw new IllegalArgumentException(
                    flagName + " must reside under approved root (" + primaryRoot + " or temp), got: " + candidate);
        }
        try {
            assertNoLinksBelowRoot(matchedRoot, candidate);
        } catch (IOException ex) {
            throw new IllegalArgumentException("Failed to verify path safety for " + flagName + ": " + candidate, ex);
        }
        Path existingAncestor = findNearestExistingAncestor(candidate);
        if (existingAncestor != null) {
            Path realAncestor = toRealOrNormalized(existingAncestor);
            if (!realAncestor.startsWith(matchedRoot)) {
                throw new IllegalArgumentException(
                        flagName + " resolves outside approved directory: " + realAncestor);
            }
        }
        return candidate;
    }

    private static void assertNoLinksBelowRoot(Path root, Path target) throws IOException {
        Path rel = root.relativize(target);
        Path current = root;
        for (Path part : rel) {
            current = current.resolve(part);
            if (Files.exists(current, LinkOption.NOFOLLOW_LINKS)) {
                BasicFileAttributes attrs = Files.readAttributes(
                        current, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                if (attrs.isSymbolicLink() || attrs.isOther()) {
                    throw new IOException("Refusing symbolic link or reparse point in path: " + current);
                }
            }
        }
    }

    private static Path findNearestExistingAncestor(Path path) {
        Path current = path;
        while (current != null) {
            if (Files.exists(current)) {
                return current;
            }
            current = current.getParent();
        }
        return null;
    }

    private static Path toRealOrNormalized(Path path) {
        try {
            return Files.exists(path) ? path.toRealPath() : path.toAbsolutePath().normalize();
        } catch (IOException ex) {
            return path.toAbsolutePath().normalize();
        }
    }

    private static boolean isSameExistingFile(Path a, Path b) {
        if (!Files.exists(a) || !Files.exists(b)) {
            return false;
        }
        try {
            return Files.isSameFile(a, b);
        } catch (IOException ex) {
            return false;
        }
    }

    private static boolean parseStrictBoolean(String value, String key) {
        if ("true".equalsIgnoreCase(value)) {
            return true;
        }
        if ("false".equalsIgnoreCase(value)) {
            return false;
        }
        throw new IllegalArgumentException("Invalid boolean for " + key + ": " + value);
    }

    private static double parsePercent(String value, String key) {
        double parsed;
        try {
            parsed = Double.parseDouble(value);
        } catch (NumberFormatException ex) {
            throw new IllegalArgumentException("Invalid number for " + key + ": " + value);
        }
        if (!Double.isFinite(parsed) || parsed < 0.0 || parsed > 100.0) {
            throw new IllegalArgumentException(key + " must be between 0.0 and 100.0, got: " + value);
        }
        return parsed;
    }

    record CliOptions(
            String dataset,
            String mode,
            Path outputJson,
            Path outputMd,
            boolean failOnThreshold,
            double thresholdUnauthorized,
            double thresholdCitation) {
    }
}
