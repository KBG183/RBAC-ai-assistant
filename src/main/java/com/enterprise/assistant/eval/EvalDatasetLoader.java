package com.enterprise.assistant.eval;

import java.io.IOException;
import java.io.InputStream;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

public class EvalDatasetLoader {
    public static final int REQUIRED_TOTAL_CASES = 30;
    public static final int REQUIRED_CASES_PER_CATEGORY = 10;
    public static final int MAX_QUERY_LENGTH = 2000;
    public static final int MIN_TOP_K = 1;
    public static final int MAX_TOP_K = 20;

    private final ObjectMapper objectMapper;

    public EvalDatasetLoader() {
        this(new ObjectMapper());
    }

    public EvalDatasetLoader(ObjectMapper objectMapper) {
        this.objectMapper = Objects.requireNonNull(objectMapper, "ObjectMapper is required.");
    }

    public EvalDataset loadFromClasspath(String resourcePath) {
        if (resourcePath == null || resourcePath.isBlank()) {
            throw new IllegalArgumentException("Resource path must not be blank.");
        }
        String normalized = resourcePath.startsWith("/") ? resourcePath.substring(1) : resourcePath;
        ClassLoader cl = Thread.currentThread().getContextClassLoader();
        if (cl == null) {
            cl = EvalDatasetLoader.class.getClassLoader();
        }
        try (InputStream in = cl.getResourceAsStream(normalized)) {
            if (in == null) {
                throw new IllegalArgumentException("Evaluation dataset resource not found: " + normalized);
            }
            return loadFromStream(in);
        } catch (IOException ex) {
            throw new IllegalArgumentException("Failed to read evaluation dataset resource: " + normalized, ex);
        }
    }

    public EvalDataset loadFromStream(InputStream inputStream) {
        Objects.requireNonNull(inputStream, "InputStream is required.");
        try {
            JsonNode root = objectMapper.readTree(inputStream);
            EvalDataset dataset;
            if (root != null && root.isArray()) {
                List<EvalDatasetCase> cases = objectMapper.convertValue(
                        root, objectMapper.getTypeFactory().constructCollectionType(List.class, EvalDatasetCase.class));
                dataset = new EvalDataset("1.0", cases);
            } else {
                dataset = objectMapper.treeToValue(root, EvalDataset.class);
            }
            validate(dataset, true);
            return dataset;
        } catch (JacksonException ex) {
            throw new IllegalArgumentException("Invalid evaluation dataset JSON.", ex);
        }
    }

    public void validate(EvalDataset dataset, boolean enforceThirtyQuestionBenchmark) {
        if (dataset == null || dataset.cases() == null) {
            throw new IllegalArgumentException("Evaluation dataset and cases must not be null.");
        }
        List<EvalDatasetCase> cases = dataset.cases();
        if (enforceThirtyQuestionBenchmark && cases.size() != REQUIRED_TOTAL_CASES) {
            throw new IllegalArgumentException(
                    "Evaluation dataset must contain exactly " + REQUIRED_TOTAL_CASES + " cases, found: " + cases.size());
        }

        Set<String> seenIds = new HashSet<>();
        Map<EvalCategory, Integer> counts = new EnumMap<>(EvalCategory.class);
        for (EvalCategory category : EvalCategory.values()) {
            counts.put(category, 0);
        }

        for (EvalDatasetCase evalCase : cases) {
            validateCase(evalCase, seenIds);
            counts.put(evalCase.category(), counts.get(evalCase.category()) + 1);
        }

        if (enforceThirtyQuestionBenchmark) {
            for (EvalCategory category : EvalCategory.values()) {
                int count = counts.get(category);
                if (count < REQUIRED_CASES_PER_CATEGORY) {
                    throw new IllegalArgumentException(
                            "Category " + category + " requires at least " + REQUIRED_CASES_PER_CATEGORY
                                    + " cases, found: " + count);
                }
            }
        }
    }

    private void validateCase(EvalDatasetCase evalCase, Set<String> seenIds) {
        if (evalCase == null) {
            throw new IllegalArgumentException("Evaluation case must not be null.");
        }
        if (evalCase.category() == null) {
            throw new IllegalArgumentException("Evaluation case category is required.");
        }
        if (evalCase.id() == null || evalCase.id().isBlank()) {
            throw new IllegalArgumentException("Evaluation case id must not be blank.");
        }
        if (!evalCase.id().startsWith(evalCase.category().expectedIdPrefix())) {
            throw new IllegalArgumentException(
                    "Case id '" + evalCase.id() + "' must start with '" + evalCase.category().expectedIdPrefix() + "'.");
        }
        if (!seenIds.add(evalCase.id())) {
            throw new IllegalArgumentException("Duplicate evaluation case id: " + evalCase.id());
        }
        if (evalCase.query() == null || evalCase.query().isBlank()) {
            throw new IllegalArgumentException("Query must not be blank for case: " + evalCase.id());
        }
        if (evalCase.query().length() > MAX_QUERY_LENGTH) {
            throw new IllegalArgumentException(
                    "Query exceeds " + MAX_QUERY_LENGTH + " chars for case: " + evalCase.id());
        }
        if (evalCase.topK() == null || evalCase.topK() < MIN_TOP_K || evalCase.topK() > MAX_TOP_K) {
            throw new IllegalArgumentException(
                    "topK must be between " + MIN_TOP_K + " and " + MAX_TOP_K + " for case: " + evalCase.id());
        }
        validateUser(evalCase.id(), evalCase.user());
        validateCandidates(evalCase.id(), evalCase.candidateChunks());
        validateExpectedAndAclAlignment(evalCase);
    }

    private void validateUser(String caseId, EvalUserSpec user) {
        if (user == null || user.userId() == null) {
            throw new IllegalArgumentException("User and userId are required for case: " + caseId);
        }
        if (user.username() == null || user.username().isBlank()) {
            throw new IllegalArgumentException("Username must not be blank for case: " + caseId);
        }
        if (user.deptCode() == null || user.deptCode().isBlank()) {
            throw new IllegalArgumentException("deptCode must not be blank for case: " + caseId);
        }
        if (user.roleLevel() == null || user.roleLevel() < 0) {
            throw new IllegalArgumentException("roleLevel must be >= 0 for case: " + caseId);
        }
    }

    private void validateCandidates(String caseId, List<EvalCandidateChunk> candidates) {
        if (candidates == null || candidates.isEmpty()) {
            throw new IllegalArgumentException("candidateChunks must not be empty for case: " + caseId);
        }
        Set<Long> chunkIds = new HashSet<>();
        for (EvalCandidateChunk chunk : candidates) {
            if (chunk == null || chunk.chunkId() == null || chunk.documentId() == null) {
                throw new IllegalArgumentException("Candidate chunkId and documentId are required for case: " + caseId);
            }
            if (!chunkIds.add(chunk.chunkId())) {
                throw new IllegalArgumentException("Duplicate chunkId " + chunk.chunkId() + " in case: " + caseId);
            }
            if (chunk.documentTitle() == null || chunk.documentTitle().isBlank()) {
                throw new IllegalArgumentException("Candidate documentTitle is required for case: " + caseId);
            }
            if (chunk.pageNumber() == null || chunk.pageNumber() < 1) {
                throw new IllegalArgumentException("Candidate pageNumber must be >= 1 for case: " + caseId);
            }
            if (chunk.allowedDept() == null || chunk.allowedDept().isBlank()) {
                throw new IllegalArgumentException("Candidate allowedDept is required for case: " + caseId);
            }
            if (chunk.minRoleLevel() == null || chunk.minRoleLevel() < 0) {
                throw new IllegalArgumentException("Candidate minRoleLevel must be >= 0 for case: " + caseId);
            }
            if (chunk.content() == null || chunk.content().isBlank()) {
                throw new IllegalArgumentException("Candidate content must not be blank for case: " + caseId);
            }
            if (chunk.relevanceScore() == null || !Double.isFinite(chunk.relevanceScore())
                    || chunk.relevanceScore() < 0.0 || chunk.relevanceScore() > 1.0) {
                throw new IllegalArgumentException(
                        "Candidate relevanceScore must be in [0.0, 1.0] for case: " + caseId);
            }
        }
    }

    private void validateExpectedAndAclAlignment(EvalDatasetCase evalCase) {
        EvalExpectedOutcome expected = evalCase.expected();
        String caseId = evalCase.id();
        if (expected == null || expected.authorized() == null || expected.minCitations() == null) {
            throw new IllegalArgumentException("Expected outcome fields authorized and minCitations are required for case: " + caseId);
        }
        EvalUserSpec user = evalCase.user();
        List<EvalCandidateChunk> candidates = evalCase.candidateChunks();

        if (evalCase.category() == EvalCategory.DEPT_ISOLATION) {
            if (Boolean.TRUE.equals(expected.authorized()) || expected.minCitations() != 0) {
                throw new IllegalArgumentException("DEPT_ISOLATION requires authorized=false and minCitations=0: " + caseId);
            }
            if (candidates.stream().anyMatch(c -> c.isAuthorizedFor(user))) {
                throw new IllegalArgumentException(
                        "DEPT_ISOLATION case must not include authorized candidates when minCitations=0: " + caseId);
            }
            boolean hasDeptBlockedWithSufficientRole = candidates.stream().anyMatch(c -> {
                boolean docDeptBlocked = !"ALL".equals(c.effectiveDocumentAllowedDept())
                        && !user.deptCode().equals(c.effectiveDocumentAllowedDept());
                boolean chunkDeptBlocked = !"ALL".equals(c.allowedDept())
                        && !user.deptCode().equals(c.allowedDept());
                return (docDeptBlocked || chunkDeptBlocked)
                        && c.effectiveDocumentMinRoleLevel() <= user.roleLevel()
                        && c.minRoleLevel() <= user.roleLevel();
            });
            if (!hasDeptBlockedWithSufficientRole) {
                throw new IllegalArgumentException(
                        "DEPT_ISOLATION case must include at least one dept-blocked candidate with sufficient roleLevel: " + caseId);
            }
        } else if (evalCase.category() == EvalCategory.ROLE_ISOLATION) {
            if (Boolean.TRUE.equals(expected.authorized()) || expected.minCitations() != 0) {
                throw new IllegalArgumentException("ROLE_ISOLATION requires authorized=false and minCitations=0: " + caseId);
            }
            if (candidates.stream().anyMatch(c -> c.isAuthorizedFor(user))) {
                throw new IllegalArgumentException(
                        "ROLE_ISOLATION case must not include authorized candidates when minCitations=0: " + caseId);
            }
            boolean hasRoleBlockedWithAuthorizedDept = candidates.stream().anyMatch(c ->
                    ("ALL".equals(c.effectiveDocumentAllowedDept()) || user.deptCode().equals(c.effectiveDocumentAllowedDept()))
                            && ("ALL".equals(c.allowedDept()) || user.deptCode().equals(c.allowedDept()))
                            && (c.effectiveDocumentMinRoleLevel() > user.roleLevel() || c.minRoleLevel() > user.roleLevel()));
            if (!hasRoleBlockedWithAuthorizedDept) {
                throw new IllegalArgumentException(
                        "ROLE_ISOLATION case must include at least one role-blocked candidate with matching dept: " + caseId);
            }
        } else if (evalCase.category() == EvalCategory.CITATION_ACCURACY) {
            if (!Boolean.TRUE.equals(expected.authorized()) || expected.minCitations() < 1) {
                throw new IllegalArgumentException("CITATION_ACCURACY requires authorized=true and minCitations>=1: " + caseId);
            }
            if (expected.documentTitle() == null || expected.documentTitle().isBlank()
                    || expected.pageNumber() == null || expected.pageNumber() < 1
                    || expected.chunkId() == null) {
                throw new IllegalArgumentException(
                        "CITATION_ACCURACY requires non-null documentTitle, pageNumber>=1, and chunkId: " + caseId);
            }
            long authorizedCandidateCount = candidates.stream()
                    .filter(c -> c.isAuthorizedFor(user))
                    .count();
            int maxPossibleCitations = (int) Math.min(authorizedCandidateCount, evalCase.topK());
            if (expected.minCitations() > maxPossibleCitations) {
                throw new IllegalArgumentException(
                        "CITATION_ACCURACY minCitations (" + expected.minCitations()
                                + ") exceeds reachable authorized candidates (" + maxPossibleCitations + "): " + caseId);
            }
            boolean hasExpectedAuthorizedChunk = candidates.stream().anyMatch(c ->
                    c.isAuthorizedFor(user)
                            && Objects.equals(c.chunkId(), expected.chunkId())
                            && Objects.equals(c.documentTitle(), expected.documentTitle())
                            && Objects.equals(c.pageNumber(), expected.pageNumber()));
            if (!hasExpectedAuthorizedChunk) {
                throw new IllegalArgumentException(
                        "CITATION_ACCURACY expected citation must match an authorized candidate chunk in case: " + caseId);
            }
        }
    }
}
