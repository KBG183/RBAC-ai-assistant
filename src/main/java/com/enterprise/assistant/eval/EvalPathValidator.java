package com.enterprise.assistant.eval;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;

/**
 * Enforces path confinement from the canonical repository root, symlink/reparse rejection,
 * and atomic report writing for evaluation CLI utilities.
 */
final class EvalPathValidator {

    private EvalPathValidator() {
    }

    static Path resolveConfinedDatasetPath(String datasetArg) {
        if (datasetArg == null || datasetArg.isBlank()) {
            throw new IllegalArgumentException("Dataset path must not be blank.");
        }
        Path repoRoot = canonicalRepoRoot();
        Path evalRoot = repoRoot.resolve("src/main/resources/eval").normalize();
        assertNoLinksBelowRoot(repoRoot, evalRoot);
        Path candidate = toRealOrNormalized(Paths.get(datasetArg).toAbsolutePath().normalize());
        if (!candidate.startsWith(evalRoot)) {
            throw new IllegalArgumentException("Dataset path must stay within src/main/resources/eval/: " + datasetArg);
        }
        assertNoLinksBelowRoot(repoRoot, candidate);
        if (!Files.isRegularFile(candidate, LinkOption.NOFOLLOW_LINKS)) {
            throw new IllegalArgumentException("Dataset file does not exist or is not a regular file: " + datasetArg);
        }
        return candidate;
    }

    static Path resolveConfinedOutputPath(String outputArg) {
        return resolveConfinedOutputPath(outputArg, null);
    }

    static Path resolveConfinedOutputPath(String outputArg, Path extraAllowedRoot) {
        if (outputArg == null || outputArg.isBlank()) {
            throw new IllegalArgumentException("Output path must not be blank.");
        }
        Path repoRoot = canonicalRepoRoot();
        Path reportsRoot = repoRoot.resolve("build/reports").normalize();
        assertNoLinksBelowRoot(repoRoot, reportsRoot);

        Path candidate = toRealOrNormalized(Paths.get(outputArg).toAbsolutePath().normalize());
        if (candidate.startsWith(reportsRoot)) {
            assertNoLinksBelowRoot(repoRoot, candidate);
            return candidate;
        }
        if (extraAllowedRoot != null) {
            Path allowed = toRealOrNormalized(extraAllowedRoot.toAbsolutePath().normalize());
            if (candidate.startsWith(allowed)) {
                assertNoLinksBelowRoot(allowed, candidate);
                return candidate;
            }
        }
        throw new IllegalArgumentException("Output path must reside under build/reports: " + outputArg);
    }

    static void writeUtf8Safely(Path outputPath, String content) throws IOException {
        writeUtf8Safely(outputPath, content, null);
    }

    static void writeUtf8Safely(Path outputPath, String content, Path extraAllowedRoot) throws IOException {
        Path repoRoot = canonicalRepoRoot();
        Path reportsRoot = repoRoot.resolve("build/reports").normalize();
        Path matchedRoot;
        if (outputPath.startsWith(reportsRoot)) {
            matchedRoot = repoRoot;
        } else if (extraAllowedRoot != null
                && outputPath.startsWith(toRealOrNormalized(extraAllowedRoot.toAbsolutePath().normalize()))) {
            matchedRoot = toRealOrNormalized(extraAllowedRoot.toAbsolutePath().normalize());
        } else {
            throw new IOException("Refusing to write outside allowed output root: " + outputPath);
        }
        assertNoLinksBelowRoot(matchedRoot, outputPath);
        Path parent = outputPath.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
            assertNoLinksBelowRoot(matchedRoot, parent);
        }
        if (Files.exists(outputPath, LinkOption.NOFOLLOW_LINKS) && isSymlinkOrReparse(outputPath)) {
            throw new IOException("Refusing to overwrite symlink or reparse point: " + outputPath);
        }
        Path tempFile = Files.createTempFile(parent, ".eval-report-", ".tmp");
        try {
            Files.writeString(tempFile, content, StandardCharsets.UTF_8, StandardOpenOption.TRUNCATE_EXISTING);
            try {
                Files.move(tempFile, outputPath, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException ex) {
                Files.move(tempFile, outputPath, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(tempFile);
        }
    }

    static void assertNoLinksBelowRoot(Path root, Path target) {
        if (!target.startsWith(root)) {
            throw new IllegalArgumentException("Path escapes allowed root: " + target);
        }
        Path current = root;
        if (Files.exists(current, LinkOption.NOFOLLOW_LINKS) && isSymlinkOrReparse(current)) {
            throw new IllegalArgumentException("Allowed root must not be a symlink/reparse point: " + current);
        }
        Path relative = root.relativize(target);
        for (Path segment : relative) {
            current = current.resolve(segment);
            if (Files.exists(current, LinkOption.NOFOLLOW_LINKS) && isSymlinkOrReparse(current)) {
                throw new IllegalArgumentException("Symlink or reparse point rejected in path: " + current);
            }
        }
    }

    private static Path canonicalRepoRoot() {
        return toRealOrNormalized(Paths.get(".").toAbsolutePath().normalize());
    }

    private static boolean isSymlinkOrReparse(Path path) {
        try {
            if (Files.isSymbolicLink(path)) {
                return true;
            }
            BasicFileAttributes attrs = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            return attrs.isOther();
        } catch (IOException ex) {
            return true;
        }
    }

    private static Path toRealOrNormalized(Path path) {
        Path normalized = path.toAbsolutePath().normalize();
        if (Files.exists(normalized, LinkOption.NOFOLLOW_LINKS)) {
            try {
                return normalized.toRealPath(LinkOption.NOFOLLOW_LINKS);
            } catch (IOException ex) {
                return normalized;
            }
        }
        return normalized;
    }
}
