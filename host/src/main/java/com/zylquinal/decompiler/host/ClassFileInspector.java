package com.zylquinal.decompiler.host;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.FieldVisitor;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.jar.JarFile;
import java.util.zip.ZipEntry;

public final class ClassFileInspector {
    private static final int MAX_CLASS_BYTES = 16_000_000;
    private final InputInspector inputInspector;

    public ClassFileInspector() {
        inputInspector = new InputInspector();
    }

    public List<ClassInfo> inspect(Path source, String className, String classPrefix, int maxClasses) {
        if (className != null && classPrefix != null) {
            throw new ValidationException("INVALID_TARGET", "use className or classPrefix, not both");
        }

        if (isClassFile(source)) {
            ClassInfo info = parse(readFile(source));
            if (className != null && !info.internalName().equals(className)) {
                throw new ValidationException("TARGET_NOT_FOUND", "className does not match the standalone class file");
            }
            if (classPrefix != null && !matchesPrefix(info.internalName(), classPrefix)) {
                throw new ValidationException("TARGET_NOT_FOUND", "no classes match the requested target");
            }
            return List.of(info);
        }

        if (className == null && classPrefix == null) {
            throw new ValidationException("INVALID_TARGET", "className or classPrefix is required for archive and directory inputs");
        }

        List<String> entries;
        try {
            if (className != null) {
                entries = inputInspector.classEntries(source, className + ".class", maxClasses);
            }
            else {
                entries = inputInspector.classEntries(source, entry ->
                        entry.equals(classPrefix + ".class")
                                || entry.startsWith(classPrefix + "$")
                                || entry.startsWith(classPrefix + "/"), maxClasses).stream()
                        .sorted(Comparator.naturalOrder()).toList();
            }
        }
        catch (IOException exception) {
            throw new ValidationException("INSPECTION_FAILED", "input could not be inspected");
        }
        if (className != null && entries.size() != 1) {
            throw new ValidationException("TARGET_NOT_FOUND", "no class matches the requested target");
        }

        List<ClassInfo> classes = new ArrayList<>(entries.size());
        for (String entry : entries) {
            ClassInfo info = parse(readEntry(source, entry));
            if (className == null || info.internalName().equals(className)) {
                classes.add(info);
            }
        }
        if (classes.isEmpty()) {
            throw new ValidationException("TARGET_NOT_FOUND", "no classes match the requested target");
        }
        return List.copyOf(classes);
    }

    private static boolean isClassFile(Path source) {
        return Files.isRegularFile(source)
                && source.getFileName().toString().toLowerCase(java.util.Locale.ROOT).endsWith(".class");
    }

    private static boolean matchesPrefix(String internalName, String prefix) {
        return internalName.equals(prefix) || internalName.startsWith(prefix + "/")
                || internalName.startsWith(prefix + "$");
    }

    private static byte[] readFile(Path path) {
        try {
            long size = Files.size(path);
            if (size > MAX_CLASS_BYTES) {
                throw new ValidationException("CLASSFILE_TOO_LARGE", "class file exceeds the 16 MB limit");
            }
            return Files.readAllBytes(path);
        }
        catch (IOException exception) {
            throw new ValidationException("CLASSFILE_READ_FAILED", "class file could not be read");
        }
    }

    private static byte[] readEntry(Path source, String entryName) {
        if (Files.isDirectory(source)) {
            Path entry = source.resolve(entryName).normalize();
            if (!entry.startsWith(source)) {
                throw new ValidationException("INVALID_TARGET", "class target escapes the source directory");
            }
            return readFile(entry);
        }

        try (JarFile jar = new JarFile(source.toFile())) {
            ZipEntry entry = jar.getEntry(entryName);
            if (entry == null || entry.isDirectory()) {
                throw new ValidationException("TARGET_NOT_FOUND", "class entry was not found");
            }
            if (entry.getSize() > MAX_CLASS_BYTES) {
                throw new ValidationException("CLASSFILE_TOO_LARGE", "class file exceeds the 16 MB limit");
            }
            return readBounded(jar.getInputStream(entry));
        }
        catch (ValidationException exception) {
            throw exception;
        }
        catch (IOException exception) {
            throw new ValidationException("CLASSFILE_READ_FAILED", "class entry could not be read");
        }
    }

    private static byte[] readBounded(InputStream input) throws IOException {
        try (InputStream stream = input; ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            int count;
            int total = 0;
            while ((count = stream.read(buffer)) != -1) {
                total += count;
                if (total > MAX_CLASS_BYTES) {
                    throw new ValidationException("CLASSFILE_TOO_LARGE", "class file exceeds the 16 MB limit");
                }
                output.write(buffer, 0, count);
            }
            return output.toByteArray();
        }
    }

    private static ClassInfo parse(byte[] bytes) {
        try {
            ClassReader reader = new ClassReader(bytes);
            Collector collector = new Collector();
            reader.accept(collector, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
            return collector.info();
        }
        catch (RuntimeException exception) {
            throw new ValidationException("INVALID_CLASSFILE", "input is not a valid Java class file");
        }
    }

    public record ClassInfo(String internalName, String superName, List<String> interfaces,
                            List<MethodInfo> methods, List<FieldInfo> fields) {
        public ClassInfo {
            interfaces = List.copyOf(interfaces);
            methods = List.copyOf(methods);
            fields = List.copyOf(fields);
        }

        public String qualifiedName() {
            return internalName.replace('/', '.');
        }
    }

    public record MethodInfo(String name, String descriptor, String signature, List<String> exceptions,
                             int access, String modifiers, boolean constructor, boolean staticInitializer,
                             boolean synthetic, boolean bridge) {
        public MethodInfo {
            exceptions = List.copyOf(exceptions);
        }
    }

    public record FieldInfo(String name, String descriptor, String signature, Object constantValue,
                            int access, String modifiers, boolean synthetic, boolean enumConstant) {
    }

    private static final class Collector extends ClassVisitor {
        private String internalName;
        private String superName;
        private List<String> interfaces = List.of();
        private final List<MethodInfo> methods = new ArrayList<>();
        private final List<FieldInfo> fields = new ArrayList<>();

        private Collector() {
            super(Opcodes.ASM9);
        }

        @Override
        public void visit(int version, int access, String name, String signature, String superName, String[] interfaces) {
            internalName = name;
            this.superName = superName;
            this.interfaces = interfaces == null ? List.of() : java.util.Arrays.stream(interfaces).toList();
        }

        @Override
        public FieldVisitor visitField(int access, String name, String descriptor, String signature, Object value) {
            fields.add(new FieldInfo(name, descriptor, signature, value, access,
                    fieldModifiers(access),
                    (access & Opcodes.ACC_SYNTHETIC) != 0, (access & Opcodes.ACC_ENUM) != 0));
            return null;
        }

        @Override
        public MethodVisitor visitMethod(int access, String name, String descriptor, String signature,
                                         String[] exceptions) {
            methods.add(new MethodInfo(name, descriptor, signature,
                    exceptions == null ? List.of() : java.util.Arrays.stream(exceptions).toList(), access,
                    methodModifiers(access), "<init>".equals(name), "<clinit>".equals(name),
                    (access & Opcodes.ACC_SYNTHETIC) != 0, (access & Opcodes.ACC_BRIDGE) != 0));
            return null;
        }

        private ClassInfo info() {
            return new ClassInfo(internalName, superName, interfaces, methods, fields);
        }

        private static String fieldModifiers(int access) {
            List<String> modifiers = new ArrayList<>();
            addModifier(modifiers, access, Opcodes.ACC_PUBLIC, "public");
            addModifier(modifiers, access, Opcodes.ACC_PROTECTED, "protected");
            addModifier(modifiers, access, Opcodes.ACC_PRIVATE, "private");
            addModifier(modifiers, access, Opcodes.ACC_STATIC, "static");
            addModifier(modifiers, access, Opcodes.ACC_FINAL, "final");
            addModifier(modifiers, access, Opcodes.ACC_VOLATILE, "volatile");
            addModifier(modifiers, access, Opcodes.ACC_TRANSIENT, "transient");
            return String.join(" ", modifiers);
        }

        private static String methodModifiers(int access) {
            List<String> modifiers = new ArrayList<>();
            addModifier(modifiers, access, Opcodes.ACC_PUBLIC, "public");
            addModifier(modifiers, access, Opcodes.ACC_PROTECTED, "protected");
            addModifier(modifiers, access, Opcodes.ACC_PRIVATE, "private");
            addModifier(modifiers, access, Opcodes.ACC_STATIC, "static");
            addModifier(modifiers, access, Opcodes.ACC_FINAL, "final");
            addModifier(modifiers, access, Opcodes.ACC_SYNCHRONIZED, "synchronized");
            addModifier(modifiers, access, Opcodes.ACC_NATIVE, "native");
            addModifier(modifiers, access, Opcodes.ACC_ABSTRACT, "abstract");
            addModifier(modifiers, access, Opcodes.ACC_STRICT, "strictfp");
            return String.join(" ", modifiers);
        }

        private static void addModifier(List<String> modifiers, int access, int flag, String name) {
            if ((access & flag) != 0) {
                modifiers.add(name);
            }
        }
    }
}
