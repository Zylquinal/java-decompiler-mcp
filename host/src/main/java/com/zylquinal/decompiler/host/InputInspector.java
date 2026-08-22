package com.zylquinal.decompiler.host;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.function.Predicate;
import java.util.zip.ZipFile;

public final class InputInspector {
    private static final int MAX_ARCHIVE_ENTRIES = 100_000;
    private static final int MAX_DIRECTORY_ENTRIES = 100_000;
    private static final long MAX_ARCHIVE_UNCOMPRESSED_BYTES = 1_000_000_000L;

    public Inspection inspect(Path input, String prefix, int offset, int limit, int maxClasses) {
        if (offset < 0 || limit < 1 || limit > 100) {
            throw new ValidationException("INVALID_PAGINATION", "offset must be non-negative and limit must be 1-100");
        }
        Predicate<String> matches = entry -> prefix == null || prefix.isBlank() || entry.startsWith(prefix);
        try {
            List<String> entries = classEntries(input, prefix, maxClasses);
            int from = Math.min(offset, entries.size());
            int to = Math.min(from + limit, entries.size());
            return new Inspection(input.toString(), entries.size(), entries.subList(from, to), to < entries.size(),
                    to < entries.size() ? to : null);
        }
        catch (IOException exception) {
            throw new ValidationException("INSPECTION_FAILED", "input could not be inspected");
        }
    }

    public List<String> classEntries(Path input, String prefix, int maxClasses) throws IOException {
        Predicate<String> matches = entry -> prefix == null || prefix.isBlank() || entry.startsWith(prefix);
        return classEntries(input, matches, maxClasses);
    }

    public List<String> classEntries(Path input, Predicate<String> matches, int maxClasses) throws IOException {
        return input.toFile().isDirectory()
                ? directoryEntries(input, matches, maxClasses)
                : input.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".class")
                ? standaloneClassEntry(input, matches)
                : archiveEntries(input, matches, maxClasses);
    }

    private List<String> directoryEntries(Path directory, Predicate<String> matches, int maxClasses) throws IOException {
        List<String> entries = new ArrayList<>();
        try (var paths = Files.walk(directory)) {
            var iterator = paths.iterator();
            int visited = 0;
            while (iterator.hasNext()) {
                Path path = iterator.next();
                if (++visited > MAX_DIRECTORY_ENTRIES) {
                    throw new ValidationException("DIRECTORY_TOO_LARGE", "directory contains too many entries");
                }
                if (!Files.isRegularFile(path)) {
                    continue;
                }
                String entry = directory.relativize(path).toString()
                        .replace(path.getFileSystem().getSeparator(), "/");
                if (entry.toLowerCase(Locale.ROOT).endsWith(".class") && matches.test(entry)) {
                    entries.add(entry);
                    if (entries.size() > maxClasses) {
                        throw new ValidationException("TOO_MANY_CLASSES", "input contains more than the configured class limit");
                    }
                }
            }
        }
        entries.sort(Comparator.naturalOrder());
        return entries;
    }

    private List<String> archiveEntries(Path archive, Predicate<String> matches, int maxClasses) throws IOException {
        List<String> entries = new ArrayList<>();
        try (ZipFile zip = new ZipFile(archive.toFile())) {
            int count = 0;
            long uncompressedBytes = 0;
            var iterator = zip.entries().asIterator();
            while (iterator.hasNext()) {
                var entry = iterator.next();
                if (++count > MAX_ARCHIVE_ENTRIES) {
                    throw new ValidationException("ARCHIVE_TOO_LARGE", "archive contains too many entries");
                }
                if (entry.getSize() > 0) {
                    uncompressedBytes += entry.getSize();
                    if (uncompressedBytes > MAX_ARCHIVE_UNCOMPRESSED_BYTES) {
                        throw new ValidationException("ARCHIVE_TOO_LARGE", "archive exceeds the uncompressed size limit");
                    }
                }
                String name = entry.getName();
                if (!entry.isDirectory() && name.toLowerCase(Locale.ROOT).endsWith(".class") && matches.test(name)) {
                    entries.add(name);
                    if (entries.size() > maxClasses) {
                        throw new ValidationException("TOO_MANY_CLASSES", "input contains more than the configured class limit");
                    }
                }
            }
        }
        entries.sort(Comparator.naturalOrder());
        return entries;
    }

    private List<String> standaloneClassEntry(Path input, Predicate<String> matches) {
        String entry = input.getFileName().toString();
        return matches.test(entry) ? List.of(entry) : List.of();
    }

    public record Inspection(String source, int totalClasses, List<String> entries, boolean hasMore, Integer nextOffset) {
        public Inspection {
            entries = List.copyOf(entries);
        }
    }
}
