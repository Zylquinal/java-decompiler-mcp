package com.zylquinal.decompiler.host;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

public record ServerConfig(
        List<Path> allowedRoots,
        Path vineflowerWorker,
        Path fernflowerWorker,
        Duration workerTimeout,
        int workerMaxHeapMb,
        int maxOutputChars,
        int maxFiles,
        int maxClasses,
        String httpHost,
        int httpPort,
        String httpToken) {

    public ServerConfig {
        allowedRoots = List.copyOf(allowedRoots);
    }

    public static ServerConfig load() {
        Path workingDirectory = Path.of(System.getProperty("user.dir")).toAbsolutePath().normalize();
        List<Path> roots = pathsFromEnv("DECOMPILER_ALLOWED_ROOTS", workingDirectory);
        return new ServerConfig(
                roots,
                configuredExecutable("VINEFLOWER_WORKER", "vineflower-worker", workingDirectory),
                configuredExecutable("FERNFLOWER_WORKER", "fernflower-worker", workingDirectory),
                Duration.ofSeconds(integerEnv("DECOMPILER_WORKER_TIMEOUT_SECONDS", 120, 5, 3600)),
                integerEnv("DECOMPILER_WORKER_MAX_HEAP_MB", 512, 128, 4096),
                integerEnv("DECOMPILER_MAX_OUTPUT_CHARS", 200_000, 1_000, 2_000_000),
                integerEnv("DECOMPILER_MAX_FILES", 20, 1, 500),
                integerEnv("DECOMPILER_MAX_CLASSES", 500, 1, 50_000),
                System.getenv().getOrDefault("DECOMPILER_HTTP_HOST", "127.0.0.1"),
                integerEnv("DECOMPILER_HTTP_PORT", 8080, 1, 65_535),
                System.getenv("DECOMPILER_HTTP_TOKEN"));
    }

    private static List<Path> pathsFromEnv(String name, Path fallback) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) {
            return List.of(realPath(fallback));
        }
        List<Path> paths = new ArrayList<>();
        for (String item : value.split(java.io.File.pathSeparator)) {
            if (!item.isBlank()) {
                paths.add(realPath(Path.of(item)));
            }
        }
        return paths.isEmpty() ? List.of(realPath(fallback)) : paths;
    }

    private static Path configuredExecutable(String envName, String defaultName, Path workingDirectory) {
        String configured = System.getenv(envName);
        if (configured != null && !configured.isBlank()) {
            return Path.of(configured);
        }
        String executableName = System.getProperty("os.name", "").toLowerCase().contains("win")
                ? defaultName + ".bat" : defaultName;
        Path developmentPath = workingDirectory.resolve(defaultName + "/build/install/" + defaultName
                + "/bin/" + executableName).normalize();
        if (Files.exists(developmentPath)) {
            return developmentPath;
        }
        Path packagedPath = packagedRoot().resolve("workers").resolve(defaultName).resolve("bin").resolve(executableName);
        return Files.exists(packagedPath) ? packagedPath : Path.of(defaultName);
    }

    private static Path packagedRoot() {
        try {
            Path location = Path.of(ServerConfig.class.getProtectionDomain().getCodeSource().getLocation().toURI());
            return location.getParent().getParent();
        }
        catch (Exception exception) {
            return Path.of(System.getProperty("user.dir"));
        }
    }

    private static int integerEnv(String name, int defaultValue, int minimum, int maximum) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) {
            return defaultValue;
        }
        try {
            int parsed = Integer.parseInt(value);
            if (parsed < minimum || parsed > maximum) {
                throw new IllegalArgumentException();
            }
            return parsed;
        }
        catch (IllegalArgumentException exception) {
            throw new IllegalArgumentException(name + " must be between " + minimum + " and " + maximum);
        }
    }

    private static Path realPath(Path path) {
        try {
            return path.toRealPath();
        }
        catch (java.io.IOException exception) {
            throw new IllegalArgumentException("Allowed root does not exist: " + path, exception);
        }
    }
}
