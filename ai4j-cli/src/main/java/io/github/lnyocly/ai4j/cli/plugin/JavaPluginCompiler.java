package io.github.lnyocly.ai4j.cli.plugin;

import io.github.lnyocly.ai4j.extension.Ai4jExtension;

import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileObject;
import javax.tools.StandardJavaFileManager;
import javax.tools.ToolProvider;
import java.io.File;
import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * In-process JDK {@link JavaCompiler} for zero-Maven single-file (or multi-file) {@link Ai4jExtension} plugins.
 * Compiles sources in ~250–400ms into {@code <pluginDir>/classes/} and writes
 * {@code META-INF/services/io.github.lnyocly.ai4j.extension.Ai4jExtension} automatically.
 */
public final class JavaPluginCompiler {

    public static final class CompileResult {
        private final boolean success;
        private final Path classesDir;
        private final List<String> extensionClasses;
        private final List<String> diagnostics;

        CompileResult(boolean success, Path classesDir, List<String> extensionClasses, List<String> diagnostics) {
            this.success = success;
            this.classesDir = classesDir;
            this.extensionClasses = Collections.unmodifiableList(extensionClasses);
            this.diagnostics = Collections.unmodifiableList(diagnostics);
        }

        public boolean isSuccess() {
            return success;
        }

        public Path getClassesDir() {
            return classesDir;
        }

        public List<String> getExtensionClasses() {
            return extensionClasses;
        }

        public List<String> getDiagnostics() {
            return diagnostics;
        }

        public String formatDiagnostics() {
            StringBuilder sb = new StringBuilder();
            for (String d : diagnostics) {
                if (sb.length() > 0) {
                    sb.append('\n');
                }
                sb.append(d);
            }
            return sb.toString();
        }
    }

    private JavaPluginCompiler() {
    }

    public static CompileResult compilePluginSources(Path pluginDir, List<Path> sourceFiles) throws IOException {
        if (sourceFiles == null || sourceFiles.isEmpty()) {
            return new CompileResult(false, null, Collections.<String>emptyList(),
                    Collections.singletonList("No Java source files found to compile."));
        }
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        if (compiler == null) {
            return new CompileResult(false, null, Collections.<String>emptyList(),
                    Collections.singletonList("JDK JavaCompiler is unavailable (running on a JRE without javac). "
                            + "Run with a JDK or provide a prebuilt .jar plugin."));
        }

        Path classesDir = pluginDir.resolve("classes");
        if (Files.exists(classesDir)) {
            deleteRecursively(classesDir);
        }
        Files.createDirectories(classesDir);

        DiagnosticCollector<JavaFileObject> collector = new DiagnosticCollector<JavaFileObject>();
        List<File> files = new ArrayList<File>();
        for (Path src : sourceFiles) {
            files.add(src.toFile());
        }

        String classpath = buildCompilerClasspath();
        List<String> options = new ArrayList<String>(Arrays.asList(
                "-d", classesDir.toAbsolutePath().toString(),
                "-encoding", "UTF-8",
                "-cp", classpath
        ));

        boolean ok;
        try (StandardJavaFileManager fileManager = compiler.getStandardFileManager(collector, Locale.ROOT, StandardCharsets.UTF_8)) {
            Iterable<? extends JavaFileObject> compilationUnits = fileManager.getJavaFileObjectsFromFiles(files);
            JavaCompiler.CompilationTask task = compiler.getTask(null, fileManager, collector, options, null, compilationUnits);
            ok = Boolean.TRUE.equals(task.call());
        }

        List<String> diagLines = new ArrayList<String>();
        for (Diagnostic<? extends JavaFileObject> d : collector.getDiagnostics()) {
            String sourceName = d.getSource() == null ? "source" : d.getSource().getName();
            diagLines.add(d.getKind() + " " + sourceName + ":" + d.getLineNumber() + ":" + d.getColumnNumber()
                    + " - " + d.getMessage(Locale.ROOT));
        }
        if (!ok) {
            return new CompileResult(false, classesDir, Collections.<String>emptyList(), diagLines);
        }

        List<String> discovered = discoverExtensionImplementations(classesDir);
        if (discovered.isEmpty()) {
            diagLines.add("ERROR: Compiled successfully, but no concrete public class implementing "
                    + Ai4jExtension.class.getName() + " was found.");
            return new CompileResult(false, classesDir, Collections.<String>emptyList(), diagLines);
        }

        Path serviceFile = classesDir.resolve("META-INF")
                .resolve("services")
                .resolve(Ai4jExtension.class.getName());
        Path parentDir = serviceFile.getParent();
        if (parentDir != null) {
            Files.createDirectories(parentDir);
        }
        StringBuilder serviceContent = new StringBuilder();
        for (String cls : discovered) {
            serviceContent.append(cls).append('\n');
        }
        Files.write(serviceFile, serviceContent.toString().getBytes(StandardCharsets.UTF_8));
        return new CompileResult(true, classesDir, discovered, diagLines);
    }

    private static List<String> discoverExtensionImplementations(final Path classesDir) throws IOException {
        final List<String> classNames = new ArrayList<String>();
        Files.walkFileTree(classesDir, new SimpleFileVisitor<Path>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                String rel = classesDir.relativize(file).toString().replace('\\', '/');
                if (rel.endsWith(".class") && !rel.contains("$")) {
                    String fqcn = rel.substring(0, rel.length() - 6).replace('/', '.');
                    classNames.add(fqcn);
                }
                return FileVisitResult.CONTINUE;
            }
        });

        List<String> matched = new ArrayList<String>();
        try (URLClassLoader probe = new URLClassLoader(
                new URL[]{classesDir.toUri().toURL()},
                Ai4jExtension.class.getClassLoader())) {
            for (String fqcn : classNames) {
                try {
                    Class<?> cls = probe.loadClass(fqcn);
                    if (Ai4jExtension.class.isAssignableFrom(cls)
                            && !cls.isInterface()
                            && !java.lang.reflect.Modifier.isAbstract(cls.getModifiers())) {
                        matched.add(fqcn);
                    }
                } catch (Throwable ignored) {
                }
            }
        }
        return matched;
    }

    private static String buildCompilerClasspath() {
        StringBuilder sb = new StringBuilder();
        String sysCp = System.getProperty("java.class.path", "");
        if (!sysCp.isEmpty()) {
            sb.append(sysCp);
        }
        // Also add code source location of Ai4jExtension (important when running from shaded jar or IDE)
        try {
            URL loc = Ai4jExtension.class.getProtectionDomain().getCodeSource().getLocation();
            if (loc != null) {
                String locPath = new File(loc.toURI()).getAbsolutePath();
                if (!sysCp.contains(locPath)) {
                    if (sb.length() > 0) {
                        sb.append(File.pathSeparator);
                    }
                    sb.append(locPath);
                }
            }
        } catch (Exception ignored) {
        }
        return sb.toString();
    }

    static void deleteRecursively(Path root) throws IOException {
        if (root == null || !Files.exists(root)) {
            return;
        }
        Files.walkFileTree(root, new SimpleFileVisitor<Path>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                Files.deleteIfExists(file);
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult postVisitDirectory(Path dir, IOException exc) throws IOException {
                Files.deleteIfExists(dir);
                return FileVisitResult.CONTINUE;
            }
        });
    }
}
