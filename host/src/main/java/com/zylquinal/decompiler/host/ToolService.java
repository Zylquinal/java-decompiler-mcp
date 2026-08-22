package com.zylquinal.decompiler.host;

import com.zylquinal.decompiler.common.WorkerFile;
import com.zylquinal.decompiler.common.WorkerRequest;
import com.zylquinal.decompiler.common.WorkerResponse;
import com.google.re2j.Pattern;
import com.google.re2j.PatternSyntaxException;
import org.objectweb.asm.Opcodes;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class ToolService {
    private static final int MAX_REGEX_LENGTH = 256;
    private static final Set<String> ALLOWED_OPTIONS = Set.of(
            "decompile-generics", "decompile-preview", "rename-members", "include-runtime",
            "include-classpath", "thread-count", "preferred-line-length", "remove-synthetic",
            "decompiler-comments", "dump-exception-on-error", "use-lvt-names", "use-method-parameters",
            "kt-enable", "variable-renaming", "log-level");
    private static final Set<String> FERNFLOWER_OPTIONS = Set.of(
            "decompile-generics", "rename-members", "include-classpath", "include-runtime",
            "remove-synthetic", "use-lvt-names", "use-method-parameters", "log-level");

    private final ServerConfig config;
    private final PathPolicy pathPolicy;
    private final InputInspector inspector;
    private final ClassFileInspector classFileInspector;
    private final WorkerRunner workerRunner;
    private final ResultStore resultStore;

    public ToolService(ServerConfig config) {
        this.config = config;
        this.pathPolicy = new PathPolicy(config.allowedRoots());
        this.inspector = new InputInspector();
        this.classFileInspector = new ClassFileInspector();
        this.workerRunner = new WorkerRunner(config);
        this.resultStore = new ResultStore();
    }

    public Map<String, Object> inspectInput(Map<String, Object> arguments) {
        Path source = pathPolicy.validateInput(string(arguments, "source", null));
        String prefix = string(arguments, "prefix", null);
        int offset = integer(arguments, "offset", 0, 0, config.maxClasses());
        int limit = integer(arguments, "limit", 20, 1, 100);
        InputInspector.Inspection inspection = inspector.inspect(source, prefix, offset, limit, config.maxClasses());
        Map<String, Object> output = new LinkedHashMap<>();
        output.put("source", inspection.source());
        output.put("totalClasses", inspection.totalClasses());
        output.put("entries", inspection.entries());
        output.put("hasMore", inspection.hasMore());
        output.put("nextOffset", inspection.nextOffset());
        return output;
    }

    public Map<String, Object> decompile(Map<String, Object> arguments) {
        Backend backend = Backend.parse(string(arguments, "backend", null));
        Path source = pathPolicy.validateInput(string(arguments, "source", null));
        List<Path> libraries = pathPolicy.validateLibraries(arguments.get("libraries") instanceof Collection<?> values
                ? new ArrayList<>(values) : List.of());
        String className = string(arguments, "className", null);
        String classPrefix = string(arguments, "classPrefix", null);
        String method = string(arguments, "method", null);
        if (className != null && classPrefix != null) {
            throw new ValidationException("INVALID_TARGET", "use className or classPrefix, not both");
        }
        if (className == null && classPrefix == null && !source.getFileName().toString().endsWith(".class")) {
            throw new ValidationException("INVALID_TARGET", "className or classPrefix is required for archive and directory inputs");
        }
        className = normalizeTarget(className);
        classPrefix = normalizeTarget(classPrefix);
        int maxOutputChars = integer(arguments, "maxOutputChars", config.maxOutputChars(), 1_000, 2_000_000);
        int maxFiles = integer(arguments, "maxFiles", config.maxFiles(), 1, config.maxFiles());
        Map<String, Object> options = options(arguments.get("options"), backend);
        if (backend == Backend.FERNFLOWER && method != null) {
            throw new ValidationException("UNSUPPORTED_OPTION", "Fernflower does not support method selection through its current public CLI");
        }
        preflightTarget(source, className == null ? classPrefix : className, maxFiles, className != null);

        WorkerRequest request = new WorkerRequest(1, "decompile", source.toString(),
                libraries.stream().map(Path::toString).toList(), className, method, classPrefix, options,
                maxOutputChars, maxFiles);
        WorkerResponse response = workerRunner.run(backend, request);
        String resultId = resultStore.put(response.backend(), response.version(), response.files());
        Map<String, Object> output = new LinkedHashMap<>();
        output.put("resultId", resultId);
        output.put("backend", response.backend());
        output.put("version", response.version());
        output.put("source", source.toString());
        output.put("files", response.files().stream().map(this::fileMap).toList());
        output.put("warnings", response.warnings());
        output.put("truncated", response.warnings().stream().anyMatch(w -> w.toLowerCase().contains("truncat")));
        return output;
    }

    public Map<String, Object> searchMethods(Map<String, Object> arguments) {
        return searchMembers(arguments, true);
    }

    public Map<String, Object> searchFields(Map<String, Object> arguments) {
        return searchMembers(arguments, false);
    }

    public Map<String, Object> getMethodCode(Map<String, Object> arguments) {
        Backend backend = Backend.parse(string(arguments, "backend", null));
        if (backend != Backend.VINEFLOWER) {
            throw new ValidationException("UNSUPPORTED_OPTION", "Fernflower does not support method-only decompilation");
        }
        Path source = pathPolicy.validateInput(string(arguments, "source", null));
        String className = normalizeTarget(string(arguments, "className", null));
        String classPrefix = string(arguments, "classPrefix", null);
        if (classPrefix != null) {
            throw new ValidationException("INVALID_TARGET", "method-only decompilation requires an exact className");
        }
        if (className == null && !isClassFile(source)) {
            throw new ValidationException("INVALID_TARGET", "className is required for archive and directory inputs");
        }

        String methodName = string(arguments, "methodName", null);
        String descriptor = string(arguments, "descriptor", null);
        int maxOutputChars = integer(arguments, "maxOutputChars", config.maxOutputChars(), 1_000, 2_000_000);
        List<Path> libraries = pathPolicy.validateLibraries(arguments.get("libraries") instanceof Collection<?> values
                ? new ArrayList<>(values) : List.of());
        Map<String, Object> options = options(arguments.get("options"), backend);

        ClassFileInspector.ClassInfo classInfo = classFileInspector.inspect(source, className, null, 1).getFirst();
        ClassFileInspector.MethodInfo method = findMethod(classInfo, methodName, descriptor);
        if (method.constructor() || method.staticInitializer()
                || (method.access() & (Opcodes.ACC_ABSTRACT | Opcodes.ACC_NATIVE)) != 0) {
            throw new ValidationException("UNSUPPORTED_METHOD", "Vineflower does not return a Java body for constructors, static initializers, abstract methods, or native methods");
        }
        String selector = classInfo.internalName() + "." + method.name() + method.descriptor();
        WorkerRequest request = new WorkerRequest(1, "decompile", source.toString(),
                libraries.stream().map(Path::toString).toList(), classInfo.internalName(), selector, null, options,
                maxOutputChars, 1);
        WorkerResponse response = workerRunner.run(backend, request);
        WorkerFile sourceFile = response.files().stream()
                .filter(file -> file.qualifiedName().equals(classInfo.qualifiedName())
                        || file.qualifiedName().equals(classInfo.internalName()))
                .findFirst()
                .orElse(null);
        if (sourceFile == null) {
            throw new WorkerException("METHOD_SOURCE_NOT_FOUND", "worker did not return source for the selected method");
        }

        String content = MethodSourceExtractor.extract(sourceFile.content(), classInfo, method);
        WorkerFile methodFile = new WorkerFile(sourceFile.entryName() + "#" + method.name(),
                sourceFile.qualifiedName() + "#" + method.name(), content);
        String resultId = resultStore.put(response.backend(), response.version(), List.of(methodFile));
        Map<String, Object> output = new LinkedHashMap<>();
        output.put("resultId", resultId);
        output.put("backend", response.backend());
        output.put("version", response.version());
        output.put("source", source.toString());
        output.put("className", classInfo.qualifiedName());
        output.put("methodName", method.name());
        output.put("descriptor", method.descriptor());
        output.put("content", content);
        output.put("warnings", response.warnings());
        output.put("truncated", response.warnings().stream().anyMatch(w -> w.toLowerCase().contains("truncat")));
        return output;
    }

    private Map<String, Object> searchMembers(Map<String, Object> arguments, boolean methods) {
        Path source = pathPolicy.validateInput(string(arguments, "source", null));
        String className = normalizeTarget(string(arguments, "className", null));
        String classPrefix = normalizeTarget(string(arguments, "classPrefix", null));
        if (className != null && classPrefix != null) {
            throw new ValidationException("INVALID_TARGET", "use className or classPrefix, not both");
        }
        if (className == null && classPrefix == null && !isClassFile(source)) {
            throw new ValidationException("INVALID_TARGET", "className or classPrefix is required for archive and directory inputs");
        }

        MemberFilter filter = memberFilter(arguments);
        int offset = integer(arguments, "offset", 0, 0, Integer.MAX_VALUE);
        int limit = integer(arguments, "limit", 100, 1, 500);
        List<ClassFileInspector.ClassInfo> classes = classFileInspector.inspect(source, className, classPrefix, config.maxClasses());
        List<Map<String, Object>> page = new ArrayList<>(limit);
        long totalMatches = 0;
        for (ClassFileInspector.ClassInfo classInfo : classes) {
            if (methods) {
                for (ClassFileInspector.MethodInfo method : classInfo.methods()) {
                    if (filter.matches(method.name())) {
                        if (totalMatches >= offset && page.size() < limit) {
                            page.add(methodMap(classInfo, method));
                        }
                        totalMatches++;
                    }
                }
            }
            else {
                for (ClassFileInspector.FieldInfo field : classInfo.fields()) {
                    if (filter.matches(field.name())) {
                        if (totalMatches >= offset && page.size() < limit) {
                            page.add(fieldMap(classInfo, field));
                        }
                        totalMatches++;
                    }
                }
            }
        }

        long nextOffset = (long) offset + page.size();
        boolean hasMore = nextOffset < totalMatches;
        Map<String, Object> output = new LinkedHashMap<>();
        output.put("source", source.toString());
        output.put("classesScanned", classes.size());
        Object totalMatchesValue;
        if (totalMatches <= Integer.MAX_VALUE) {
            totalMatchesValue = Integer.valueOf((int) totalMatches);
        }
        else {
            totalMatchesValue = Long.valueOf(totalMatches);
        }
        output.put("totalMatches", totalMatchesValue);
        output.put("matches", page);
        output.put("hasMore", hasMore);
        output.put("nextOffset", hasMore ? numberValue(nextOffset) : null);
        return output;
    }

    private MemberFilter memberFilter(Map<String, Object> arguments) {
        String name = string(arguments, "name", null);
        String regex = string(arguments, "nameRegex", null);
        if (name != null && regex != null) {
            throw new ValidationException("INVALID_FILTER", "use name or nameRegex, not both");
        }
        if (regex == null) {
            return new MemberFilter(name, null);
        }
        if (regex.length() > MAX_REGEX_LENGTH) {
            throw new ValidationException("INVALID_REGEX", "nameRegex must be at most 256 characters");
        }
        try {
            return new MemberFilter(null, Pattern.compile(regex));
        }
        catch (PatternSyntaxException exception) {
            throw new ValidationException("INVALID_REGEX", "nameRegex is not a valid RE2-compatible regular expression");
        }
    }

    private static ClassFileInspector.MethodInfo findMethod(ClassFileInspector.ClassInfo classInfo,
                                                             String methodName, String descriptor) {
        List<ClassFileInspector.MethodInfo> candidates = classInfo.methods().stream()
                .filter(method -> method.name().equals(methodName))
                .filter(method -> descriptor == null || method.descriptor().equals(descriptor))
                .toList();
        if (candidates.isEmpty()) {
            throw new ValidationException("METHOD_NOT_FOUND", "no method matches the requested name and descriptor");
        }
        if (candidates.size() > 1) {
            throw new ValidationException("METHOD_AMBIGUOUS", "descriptor is required for overloaded methods");
        }
        return candidates.getFirst();
    }

    private static Map<String, Object> methodMap(ClassFileInspector.ClassInfo classInfo,
                                                   ClassFileInspector.MethodInfo method) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("className", classInfo.qualifiedName());
        result.put("name", method.name());
        result.put("descriptor", method.descriptor());
        result.put("signature", method.signature());
        result.put("exceptions", method.exceptions().stream().map(ToolService::qualifiedName).toList());
        result.put("access", method.access());
        result.put("modifiers", method.modifiers());
        result.put("constructor", method.constructor());
        result.put("staticInitializer", method.staticInitializer());
        result.put("synthetic", method.synthetic());
        result.put("bridge", method.bridge());
        return result;
    }

    private static Map<String, Object> fieldMap(ClassFileInspector.ClassInfo classInfo,
                                                  ClassFileInspector.FieldInfo field) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("className", classInfo.qualifiedName());
        result.put("name", field.name());
        result.put("descriptor", field.descriptor());
        result.put("signature", field.signature());
        result.put("constantValue", field.constantValue());
        result.put("access", field.access());
        result.put("modifiers", field.modifiers());
        result.put("synthetic", field.synthetic());
        result.put("enumConstant", field.enumConstant());
        return result;
    }

    private record MemberFilter(String exactName, Pattern pattern) {
        private boolean matches(String value) {
            return exactName == null && pattern == null
                    || exactName != null && exactName.equals(value)
                    || pattern != null && pattern.matcher(value).find();
        }
    }

    private static String qualifiedName(String internalName) {
        return internalName.replace('/', '.');
    }

    private static Object numberValue(long value) {
        if (value <= Integer.MAX_VALUE) {
            return Integer.valueOf((int) value);
        }
        return Long.valueOf(value);
    }

    public Map<String, Object> readResult(Map<String, Object> arguments) {
        String resultId = string(arguments, "resultId", null);
        ResultStore.StoredResult result = resultStore.get(resultId);
        int offset = integer(arguments, "offset", 0, 0, Integer.MAX_VALUE);
        int limit = integer(arguments, "maxChars", 20_000, 1, 100_000);
        String text = result.text();
        int from = Math.min(offset, text.length());
        int to = Math.min(from + limit, text.length());
        Map<String, Object> output = new LinkedHashMap<>();
        output.put("resultId", result.id());
        output.put("backend", result.backend());
        output.put("version", result.version());
        output.put("offset", from);
        output.put("content", text.substring(from, to));
        output.put("hasMore", to < text.length());
        output.put("nextOffset", to < text.length() ? to : null);
        return output;
    }

    public Map<String, Object> capabilities() {
        Map<String, Object> workers = new LinkedHashMap<>();
        workers.put("vineflower", workerMap(config.vineflowerWorker()));
        workers.put("fernflower", workerMap(config.fernflowerWorker()));

        Map<String, Object> backendFeatures = new LinkedHashMap<>();
        for (Backend backend : Backend.values()) {
            backendFeatures.put(backend.id(), Map.of(
                    "version", backend.version(),
                    "supportsMethodSelection", backend.supportsMethodSelection(),
                    "supportedOptions", supportedOptions(backend)));
        }

        Map<String, Object> output = new LinkedHashMap<>();
        output.put("backends", List.of("vineflower", "fernflower"));
        output.put("backendFeatures", backendFeatures);
        output.put("workers", workers);
        output.put("vineflowerWorker", config.vineflowerWorker().toString());
        output.put("fernflowerWorker", config.fernflowerWorker().toString());
        output.put("allowedRoots", config.allowedRoots().stream().map(Path::toString).toList());
        output.put("workerTimeoutSeconds", config.workerTimeout().toSeconds());
        output.put("maxOutputChars", config.maxOutputChars());
        output.put("maxFiles", config.maxFiles());
        output.put("maxClasses", config.maxClasses());
        output.put("limits", Map.of(
                "workerTimeoutSeconds", config.workerTimeout().toSeconds(),
                "workerMaxHeapMb", config.workerMaxHeapMb(),
                "maxOutputChars", config.maxOutputChars(),
                "maxFiles", config.maxFiles(),
                "maxClasses", config.maxClasses()));
        output.put("workflow", List.of(
                "Call decompiler_inspect_input for archives and directories.",
                "Use decompiler_search_methods or decompiler_search_fields with name or nameRegex to locate declared members.",
                "Pass exactly one of className or classPrefix to decompiler_decompile_class and the member search tools.",
                "Use decompiler_get_method_code with Vineflower, methodName, and descriptor for one method body.",
                "Use decompiler_read_result to retrieve large cached output."));
        return output;
    }

    private Map<String, Object> workerMap(Path worker) {
        return Map.of(
                "path", worker.toString(),
                "available", java.nio.file.Files.isRegularFile(worker)
                        && (java.nio.file.Files.isExecutable(worker)
                        || System.getProperty("os.name", "").toLowerCase().contains("win")));
    }

    private List<String> supportedOptions(Backend backend) {
        return ALLOWED_OPTIONS.stream()
                .filter(option -> backend != Backend.FERNFLOWER || FERNFLOWER_OPTIONS.contains(option))
                .sorted()
                .toList();
    }

    private void preflightTarget(Path source, String target, int maxFiles, boolean exactClass) {
        if (target == null || isClassFile(source)) {
            return;
        }
        String inspectionPrefix = exactClass ? target + ".class" : target;
        InputInspector.Inspection inspection = inspector.inspect(source, inspectionPrefix, 0, maxFiles, config.maxClasses());
        if (inspection.totalClasses() == 0) {
            throw new ValidationException("TARGET_NOT_FOUND", "no classes match the requested target");
        }
        if (inspection.hasMore()) {
            throw new ValidationException("TOO_MANY_TARGETS", "target matches more than maxFiles classes");
        }
    }

    private Map<String, Object> options(Object raw, Backend backend) {
        if (raw == null) {
            return Map.of();
        }
        if (!(raw instanceof Map<?, ?> input)) {
            throw new ValidationException("INVALID_OPTIONS", "options must be an object");
        }
        Map<String, Object> options = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : input.entrySet()) {
            if (!(entry.getKey() instanceof String key) || !ALLOWED_OPTIONS.contains(key)) {
                throw new ValidationException("INVALID_OPTION", "unsupported decompiler option: " + entry.getKey());
            }
            if (backend == Backend.FERNFLOWER && !FERNFLOWER_OPTIONS.contains(key)) {
                throw new ValidationException("UNSUPPORTED_OPTION", "option is not supported by Fernflower: " + key);
            }
            Object value = entry.getValue();
            if (!(value instanceof String || value instanceof Number || value instanceof Boolean)) {
                throw new ValidationException("INVALID_OPTION", "option values must be strings, numbers, or booleans");
            }
            options.put(key, value);
        }
        return Map.copyOf(options);
    }

    private static String normalizeTarget(String target) {
        if (target == null) {
            return null;
        }
        String normalized = target.trim();
        if (normalized.toLowerCase(java.util.Locale.ROOT).endsWith(".class")) {
            normalized = normalized.substring(0, normalized.length() - ".class".length());
        }
        normalized = normalized.replace('.', '/');
        while (normalized.endsWith("/")) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        return normalized;
    }

    private static boolean isClassFile(Path source) {
        return java.nio.file.Files.isRegularFile(source)
                && source.getFileName().toString().toLowerCase(java.util.Locale.ROOT).endsWith(".class");
    }

    private Map<String, Object> fileMap(WorkerFile file) {
        return Map.of(
                "entryName", file.entryName(),
                "qualifiedName", file.qualifiedName(),
                "content", file.content());
    }

    private static String string(Map<String, Object> arguments, String name, String defaultValue) {
        Object value = arguments.get(name);
        if (value == null) {
            return defaultValue;
        }
        if (!(value instanceof String string) || string.isBlank()) {
            throw new ValidationException("INVALID_ARGUMENT", name + " must be a non-empty string");
        }
        return string;
    }

    private static int integer(Map<String, Object> arguments, String name, int defaultValue, int minimum, int maximum) {
        Object value = arguments.get(name);
        if (value == null) {
            return defaultValue;
        }
        if (!(value instanceof Number number)) {
            throw new ValidationException("INVALID_ARGUMENT", name + " must be an integer");
        }
        int result = number.intValue();
        if (result < minimum || result > maximum || number.doubleValue() != result) {
            throw new ValidationException("INVALID_ARGUMENT", name + " must be between " + minimum + " and " + maximum);
        }
        return result;
    }

}
