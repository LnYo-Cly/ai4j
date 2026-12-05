package io.github.lnyocly.ai4j.harness.hub;

import org.junit.Assert;
import org.junit.Test;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Enforces the pure-center zero-execution boundary and Boot 2/3/4 bytecode hygiene
 * of {@code ai4j-harness-hub}.
 */
public class HarnessHubBoundaryArchitectureTest {

    private static final List<String> FORBIDDEN_EXECUTION_CLASSES = Arrays.asList(
            "io.github.lnyocly.ai4j.coding.CodingAgent",
            "io.github.lnyocly.ai4j.cli.CliApplication",
            "io.github.lnyocly.ai4j.sandbox.Sandbox"
    );

    private static final List<String> FORBIDDEN_CONSTANT_POOL_FRAGMENTS = Arrays.asList(
            "javax/servlet/",
            "jakarta/servlet/",
            "javax/annotation/",
            "com/alibaba/fastjson2/",
            "com/alibaba/fastjson/",
            "io/github/lnyocly/ai4j/coding/",
            "io/github/lnyocly/ai4j/cli/",
            "io/github/lnyocly/ai4j/sandbox/"
    );

    @Test
    public void classpathMustExcludeLocalExecutionModules() {
        for (String forbiddenClass : FORBIDDEN_EXECUTION_CLASSES) {
            try {
                Class.forName(forbiddenClass, false, HarnessHubApplication.class.getClassLoader());
                Assert.fail("Pure-center hub must never have execution class on classpath: " + forbiddenClass);
            } catch (ClassNotFoundException expected) {
                // Expected: pure-center boundary preserved.
            }
        }
    }

    @Test
    public void pomMustNotDeclareLocalExecutionDependencies() throws Exception {
        Path pomPath = resolveModulePom();
        Assert.assertTrue("Expected pom.xml at " + pomPath, Files.isRegularFile(pomPath));
        String pomContent = new String(Files.readAllBytes(pomPath), StandardCharsets.UTF_8);

        // Strip enforcer <bannedDependencies> and dependency <exclusions> blocks before checking declared dependencies.
        String declaredOnly = pomContent
                .replaceAll("(?s)<bannedDependencies>.*?</bannedDependencies>", "")
                .replaceAll("(?s)<exclusions>.*?</exclusions>", "");
        Assert.assertFalse("pom.xml must not depend on ai4j-coding", declaredOnly.contains(">ai4j-coding<"));
        Assert.assertFalse("pom.xml must not depend on ai4j-cli", declaredOnly.contains(">ai4j-cli<"));
        Assert.assertFalse("pom.xml must not depend on ai4j-sandbox", declaredOnly.contains(">ai4j-sandbox<"));
        Assert.assertFalse("pom.xml must not depend on fastjson2", declaredOnly.contains("fastjson2"));
        Assert.assertFalse("pom.xml must not depend on fastjson", declaredOnly.contains(">fastjson<"));
    }

    @Test
    public void compiledClassesMustHaveZeroServletAnnotationFastjsonOrExecutorReferences() throws Exception {
        Path classesDir = resolveClassesDirectory(HarnessHubApplication.class);
        Assert.assertTrue("Expected classes directory at " + classesDir, Files.isDirectory(classesDir));

        List<Path> classFiles;
        try (Stream<Path> walk = Files.walk(classesDir)) {
            classFiles = walk.filter(path -> Files.isRegularFile(path) && path.getFileName().toString().endsWith(".class"))
                    .collect(Collectors.toList());
        }
        Assert.assertFalse("Expected compiled class files in " + classesDir, classFiles.isEmpty());

        List<String> violations = new ArrayList<String>();
        for (Path classFile : classFiles) {
            for (String entry : readConstantPoolUtf8Entries(classFile)) {
                for (String forbidden : FORBIDDEN_CONSTANT_POOL_FRAGMENTS) {
                    if (entry.contains(forbidden)) {
                        violations.add(classesDir.relativize(classFile) + " -> " + entry);
                    }
                }
            }
        }
        Assert.assertTrue("Forbidden bytecode references found: " + violations, violations.isEmpty());
    }

    @Test
    public void defaultApplicationYamlShouldEnableVirtualThreadsAndKeepPublicBoardDisabled() throws Exception {
        Path classesDir = resolveClassesDirectory(HarnessHubApplication.class);
        Path appYml = classesDir.resolve("application.yml");
        Assert.assertTrue("Expected application.yml at " + appYml, Files.isRegularFile(appYml));
        String yml = new String(Files.readAllBytes(appYml), StandardCharsets.UTF_8);

        Assert.assertTrue("Virtual threads must be enabled by default in application.yml",
                yml.contains("virtual:") && yml.contains("enabled: true"));
        Assert.assertTrue("Public board must default to disabled",
                yml.contains("AI4J_HARNESS_PUBLIC_BOARD_ENABLED:false"));
        Assert.assertTrue("Actuator exposure must include health,prometheus",
                yml.contains("include: health,prometheus"));
        Assert.assertFalse("Actuator exposure must not expose heapdump", yml.contains("heapdump"));
        Assert.assertFalse("Actuator exposure must not expose env", yml.contains("include: env"));
    }

    private static Path resolveModulePom() throws URISyntaxException {
        Path classesDir = resolveClassesDirectory(HarnessHubApplication.class);
        Path moduleDir = classesDir.getParent() != null ? classesDir.getParent().getParent() : Paths.get(".");
        return moduleDir.resolve("pom.xml");
    }

    private static Path resolveClassesDirectory(Class<?> anchor) throws URISyntaxException {
        URL location = anchor.getProtectionDomain().getCodeSource().getLocation();
        if (location != null) {
            Path path = Paths.get(location.toURI());
            if (Files.isDirectory(path)) {
                return path;
            }
        }
        return Paths.get("target", "classes").toAbsolutePath().normalize();
    }

    private static List<String> readConstantPoolUtf8Entries(Path classFile) throws IOException {
        List<String> entries = new ArrayList<String>();
        try (InputStream raw = Files.newInputStream(classFile);
             DataInputStream in = new DataInputStream(new BufferedInputStream(raw))) {
            int magic = in.readInt();
            if (magic != 0xCAFEBABE) {
                return Collections.emptyList();
            }
            in.readUnsignedShort(); // minor
            in.readUnsignedShort(); // major
            int cpCount = in.readUnsignedShort();
            for (int i = 1; i < cpCount; i++) {
                int tag = in.readUnsignedByte();
                switch (tag) {
                    case 1: // Utf8
                        entries.add(in.readUTF());
                        break;
                    case 3: // Integer
                    case 4: // Float
                    case 9: // Fieldref
                    case 10: // Methodref
                    case 11: // InterfaceMethodref
                    case 12: // NameAndType
                    case 17: // Dynamic
                    case 18: // InvokeDynamic
                        skipFully(in, 4);
                        break;
                    case 5: // Long
                    case 6: // Double
                        skipFully(in, 8);
                        i++; // occupies two slots
                        break;
                    case 7: // Class
                    case 8: // String
                    case 16: // MethodType
                    case 19: // Module
                    case 20: // Package
                        skipFully(in, 2);
                        break;
                    case 15: // MethodHandle
                        skipFully(in, 3);
                        break;
                    default:
                        throw new IOException("Unsupported constant pool tag " + tag + " in " + classFile);
                }
            }
        }
        return entries;
    }

    private static void skipFully(DataInputStream in, int bytes) throws IOException {
        int remaining = bytes;
        while (remaining > 0) {
            int skipped = in.skipBytes(remaining);
            if (skipped <= 0) {
                if (in.read() < 0) {
                    throw new EOFException("Unexpected EOF skipping constant pool entry");
                }
                remaining--;
            } else {
                remaining -= skipped;
            }
        }
    }
}
