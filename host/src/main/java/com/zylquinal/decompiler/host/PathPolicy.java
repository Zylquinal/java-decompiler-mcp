package com.zylquinal.decompiler.host;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

public final class PathPolicy {
    private static final long MAX_INPUT_FILE_BYTES = 512_000_000L;
    private final List<Path> allowedRoots;

    public PathPolicy(List<Path> allowedRoots) {
        this.allowedRoots = List.copyOf(allowedRoots);
    }

    public Path validateInput(String value) {
        if (value == null || value.isBlank()) {
            throw new ValidationException("INVALID_PATH", "source is required");
        }
        Path path = Path.of(value);
        try {
            Path real = path.toRealPath();
            if (!Files.isRegularFile(real) && !Files.isDirectory(real)) {
                throw new ValidationException("INVALID_PATH", "source must be a file or directory");
            }
            if (Files.isRegularFile(real) && Files.size(real) > MAX_INPUT_FILE_BYTES) {
                throw new ValidationException("INPUT_TOO_LARGE", "input file exceeds the 512 MB limit");
            }
            if (!isAllowed(real)) {
                throw new ValidationException("PATH_FORBIDDEN", "source is outside the configured allowed roots");
            }
            if (Files.isDirectory(real)) {
                validateDirectoryLinks(real);
            }
            return real;
        }
        catch (IOException exception) {
            throw new ValidationException("INVALID_PATH", "source does not exist or cannot be read");
        }
    }

    public List<Path> validateLibraries(List<?> values) {
        if (values == null) {
            return List.of();
        }
        if (values.size() > 50) {
            throw new ValidationException("TOO_MANY_LIBRARIES", "at most 50 libraries may be supplied");
        }
        return values.stream().map(value -> {
            if (!(value instanceof String string)) {
                throw new ValidationException("INVALID_LIBRARY", "library paths must be strings");
            }
            return validateInput(string);
        }).toList();
    }

    private boolean isAllowed(Path path) {
        return allowedRoots.stream().anyMatch(root -> path.startsWith(root));
    }

    private void validateDirectoryLinks(Path directory) throws IOException {
        try (var paths = Files.walk(directory)) {
            var iterator = paths.iterator();
            int visited = 0;
            long totalBytes = 0;
            while (iterator.hasNext()) {
                Path path = iterator.next();
                if (++visited > 100_000) {
                    throw new ValidationException("DIRECTORY_TOO_LARGE", "directory contains too many entries");
                }
                if (Files.isSymbolicLink(path) && !isAllowed(path.toRealPath())) {
                    throw new ValidationException("PATH_FORBIDDEN", "directory contains a symlink outside the allowed roots");
                }
                if (Files.isRegularFile(path)) {
                    totalBytes += Files.size(path);
                    if (totalBytes > MAX_INPUT_FILE_BYTES) {
                        throw new ValidationException("INPUT_TOO_LARGE", "directory contents exceed the 512 MB limit");
                    }
                }
            }
        }
    }
}
