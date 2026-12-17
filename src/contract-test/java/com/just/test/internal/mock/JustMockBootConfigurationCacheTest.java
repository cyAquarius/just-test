package com.just.test.internal.mock;

import com.just.test.demo.justtest.JustTestApplication;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.tools.DiagnosticCollector;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileObject;
import javax.tools.StandardJavaFileManager;
import javax.tools.ToolProvider;
import java.io.IOException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JustMockBootConfigurationCacheTest {

    @Test
    void repeatedLookupInTheSamePackageReturnsTheSameStartupClass(@TempDir Path tempDir) throws Exception {
        ScanClassLoader loader = new ScanClassLoader(tempDir);
        String pkg = "com.just.test.internal.mock.bootcfg.repeat";
        loader.addBoot(pkg + ".BootApp");
        loader.addPlain(pkg + ".Plain");
        Class<?> probe = loader.probe(pkg + ".Probe");
        Class<?> child = loader.probe(pkg + ".child.ChildProbe");

        Class<?> fromChild = JustMockKnownSources.findBootConfiguration(child);
        assertEquals(pkg + ".BootApp", fromChild.getName());
        assertSame(loader, fromChild.getClassLoader());
        int afterFirst = loader.attempts();
        assertTrue(afterFirst > 0, loader.trace());

        assertSame(fromChild, JustMockKnownSources.findBootConfiguration(child));
        assertSame(fromChild, JustMockKnownSources.findBootConfiguration(probe));
        assertEquals(afterFirst, loader.attempts(), loader.trace());
    }

    @Test
    void sameClassLoaderKeepsPackagesSeparate(@TempDir Path tempDir) throws Exception {
        ScanClassLoader loader = new ScanClassLoader(tempDir);
        String alpha = "com.just.test.internal.mock.bootcfg.pkg.alpha";
        String beta = "com.just.test.internal.mock.bootcfg.pkg.beta";
        loader.addBoot(alpha + ".BootAlpha");
        Class<?> alphaProbe = loader.probe(alpha + ".Probe");
        Class<?> betaProbe = loader.probe(beta + ".Probe");

        Class<?> foundAlpha = JustMockKnownSources.findBootConfiguration(alphaProbe);
        Class<?> foundBeta = JustMockKnownSources.findBootConfiguration(betaProbe);

        assertEquals(alpha + ".BootAlpha", foundAlpha.getName());
        assertSame(loader, foundAlpha.getClassLoader());
        assertNull(foundBeta);
        int afterBeta = loader.attempts();
        assertNull(JustMockKnownSources.findBootConfiguration(betaProbe));
        assertSame(foundAlpha, JustMockKnownSources.findBootConfiguration(alphaProbe));
        assertEquals(afterBeta, loader.attempts(), loader.trace());
    }

    @Test
    void differentClassLoadersDoNotShareStartupClasses(@TempDir Path tempDir) throws Exception {
        String pkg = "com.just.test.internal.mock.bootcfg.split";
        ScanClassLoader loaderA = new ScanClassLoader(tempDir.resolve("a"));
        ScanClassLoader loaderB = new ScanClassLoader(tempDir.resolve("b"));
        loaderA.addBoot(pkg + ".BootA");
        loaderB.addBoot(pkg + ".BootB");
        Class<?> probeA = loaderA.probe(pkg + ".Probe");
        Class<?> probeB = loaderB.probe(pkg + ".Probe");

        Class<?> foundA = JustMockKnownSources.findBootConfiguration(probeA);
        int beforeB = loaderB.attempts();
        Class<?> foundB = JustMockKnownSources.findBootConfiguration(probeB);

        assertEquals(pkg + ".BootA", foundA.getName());
        assertEquals(pkg + ".BootB", foundB.getName());
        assertSame(loaderA, foundA.getClassLoader());
        assertSame(loaderB, foundB.getClassLoader());
        assertFalse(foundA.equals(foundB));
        assertTrue(loaderB.attempts() > beforeB, loaderB.trace());
        int afterBoth = loaderA.attempts() + loaderB.attempts();
        assertSame(foundA, JustMockKnownSources.findBootConfiguration(probeA));
        assertSame(foundB, JustMockKnownSources.findBootConfiguration(probeB));
        assertEquals(afterBoth, loaderA.attempts() + loaderB.attempts(), loaderA.trace() + loaderB.trace());
    }

    @Test
    void missingStartupClassIsRemembered(@TempDir Path tempDir) throws Exception {
        ScanClassLoader loader = new ScanClassLoader(tempDir);
        Class<?> probe = loader.probe("com.just.test.internal.mock.bootcfg.empty.child.Probe");

        assertNull(JustMockKnownSources.findBootConfiguration(probe));
        int afterMiss = loader.attempts();
        assertTrue(afterMiss > 1, loader.trace());

        assertNull(JustMockKnownSources.findBootConfiguration(probe));
        assertEquals(afterMiss, loader.attempts(), loader.trace());
    }

    @Test
    void multipleStartupClassesOnTheSameLevelStayNull(@TempDir Path tempDir) throws Exception {
        ScanClassLoader loader = new ScanClassLoader(tempDir);
        String pkg = "com.just.test.internal.mock.bootcfg.multiple";
        loader.addBoot(pkg + ".FirstBoot");
        loader.addBoot(pkg + ".SecondBoot");
        Class<?> probe = loader.probe(pkg + ".Probe");

        assertNull(JustMockKnownSources.findBootConfiguration(probe));
        String resourcePath = pkg.replace('.', '/');
        for (String attempt : loader.attemptList()) {
            assertTrue(attempt.equals(resourcePath) || attempt.startsWith(resourcePath + "/"), loader.trace());
        }
        int afterMultiple = loader.attempts();
        assertTrue(afterMultiple > 0, loader.trace());

        assertNull(JustMockKnownSources.findBootConfiguration(probe));
        assertEquals(afterMultiple, loader.attempts(), loader.trace());
    }

    @Test
    void parentDirectoryListingFailureIsNotCached(@TempDir Path tempDir) throws Exception {
        ScanClassLoader loader = new ScanClassLoader(tempDir);
        String parent = "com.just.test.internal.mock.bootcfg.iofail";
        loader.addBoot(parent + ".BootApp");
        Class<?> probe = loader.probe(parent + ".child.Probe");
        loader.failDirectory(parent);

        assertNull(JustMockKnownSources.findBootConfiguration(probe));
        int afterFailure = loader.attempts();
        assertTrue(loader.attemptList().contains(parent.replace('.', '/')), loader.trace());

        loader.clearFailures();
        Class<?> found = JustMockKnownSources.findBootConfiguration(probe);
        assertEquals(parent + ".BootApp", found.getName());
        assertSame(loader, found.getClassLoader());
        assertTrue(loader.attempts() > afterFailure, loader.trace());

        int afterSuccess = loader.attempts();
        assertSame(found, JustMockKnownSources.findBootConfiguration(probe));
        assertEquals(afterSuccess, loader.attempts(), loader.trace());
    }

    @Test
    void startingDirectoryListingFailureIsNotCached(@TempDir Path tempDir) throws Exception {
        ScanClassLoader loader = new ScanClassLoader(tempDir);
        String pkg = "com.just.test.internal.mock.bootcfg.iostart";
        loader.addBoot(pkg + ".BootApp");
        Class<?> probe = loader.probe(pkg + ".Probe");
        loader.failDirectory(pkg);

        assertNull(JustMockKnownSources.findBootConfiguration(probe));
        loader.clearFailures();

        Class<?> found = JustMockKnownSources.findBootConfiguration(probe);
        assertEquals(pkg + ".BootApp", found.getName());
        assertSame(loader, found.getClassLoader());
        int afterSuccess = loader.attempts();
        assertSame(found, JustMockKnownSources.findBootConfiguration(probe));
        assertEquals(afterSuccess, loader.attempts(), loader.trace());
    }

    @Test
    void repeatedLookupOfARealStartupPackageReturnsTheSameClass() {
        Class<?> first = JustMockKnownSources.findBootConfiguration(JustTestApplication.class);
        Class<?> second = JustMockKnownSources.findBootConfiguration(JustTestApplication.class);

        assertSame(JustTestApplication.class, first);
        assertSame(first, second);
    }

    @Test
    void cacheKeyUsesTheClassLoaderInstance() {
        ClassLoader first = new ClassLoader(getClass().getClassLoader()) {
        };
        ClassLoader second = new ClassLoader(getClass().getClassLoader()) {
        };
        JustMockKnownSources.BootConfigurationCacheKey left =
                new JustMockKnownSources.BootConfigurationCacheKey(first, "com.example.app");
        JustMockKnownSources.BootConfigurationCacheKey leftAgain =
                new JustMockKnownSources.BootConfigurationCacheKey(first, "com.example.app");
        JustMockKnownSources.BootConfigurationCacheKey right =
                new JustMockKnownSources.BootConfigurationCacheKey(second, "com.example.app");
        JustMockKnownSources.BootConfigurationCacheKey otherPackage =
                new JustMockKnownSources.BootConfigurationCacheKey(first, "com.example.other");

        assertEquals(left, leftAgain);
        assertEquals(left.hashCode(), leftAgain.hashCode());
        assertFalse(left.equals(right));
        assertFalse(left.equals(otherPackage));
        assertFalse(left.equals(null));
        assertFalse(left.equals("com.example.app"));

        Map<JustMockKnownSources.BootConfigurationCacheKey, String> keys =
                new HashMap<JustMockKnownSources.BootConfigurationCacheKey, String>();
        keys.put(left, "left");
        keys.put(right, "right");
        assertEquals("left", keys.get(leftAgain));
        assertEquals("right", keys.get(right));
    }

    /**
     * 只暴露夹具目录里的 class，避免沿包向上时扫到测试 classpath 里真正的启动类。
     * {@code getResources} 抛出的 IOException 用来模拟列目录失败。
     */
    private static final class ScanClassLoader extends ClassLoader {
        private final Path root;
        private final Path sources;
        private final List<String> attempts = new ArrayList<String>();
        private final Set<String> failingDirectories = new LinkedHashSet<String>();

        private ScanClassLoader(Path root) throws IOException {
            super(ScanClassLoader.class.getClassLoader());
            this.root = root;
            this.sources = root.resolve("sources");
            Files.createDirectories(this.sources);
        }

        private Class<?> probe(String className) throws IOException {
            return define(className, false);
        }

        private void addBoot(String className) throws IOException {
            compile(className, true);
        }

        private void addPlain(String className) throws IOException {
            compile(className, false);
        }

        private void failDirectory(String packageName) {
            failingDirectories.add(packageName.replace('.', '/'));
        }

        private void clearFailures() {
            failingDirectories.clear();
        }

        private int attempts() {
            return attempts.size();
        }

        private List<String> attemptList() {
            return attempts;
        }

        private String trace() {
            return attempts.toString();
        }

        private Class<?> define(String className, boolean bootConfiguration) throws IOException {
            compile(className, bootConfiguration);
            byte[] bytes = Files.readAllBytes(classFile(className));
            return defineClass(className, bytes, 0, bytes.length);
        }

        private void compile(String className, boolean bootConfiguration) throws IOException {
            int dot = className.lastIndexOf('.');
            String packageName = className.substring(0, dot);
            String simpleName = className.substring(dot + 1);
            Path source = sources.resolve(simpleName + ".java");
            StringBuilder text = new StringBuilder();
            text.append("package ").append(packageName).append(";\n");
            if (bootConfiguration) {
                text.append("import org.springframework.boot.SpringBootConfiguration;\n");
                text.append("@SpringBootConfiguration\n");
            }
            text.append("public class ").append(simpleName).append(" {}\n");
            Files.write(source, text.toString().getBytes(StandardCharsets.UTF_8));

            JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
            if (compiler == null) {
                throw new IllegalStateException("A JDK is required to compile the boot configuration fixture");
            }
            DiagnosticCollector<JavaFileObject> diagnostics = new DiagnosticCollector<JavaFileObject>();
            StandardJavaFileManager files = compiler.getStandardFileManager(diagnostics, null, StandardCharsets.UTF_8);
            try {
                Iterable<? extends JavaFileObject> units = files.getJavaFileObjects(source.toFile());
                List<String> options = Arrays.asList(
                        "-classpath", System.getProperty("java.class.path"),
                        "-encoding", "UTF-8",
                        "-d", root.toAbsolutePath().toString());
                Boolean compiled = compiler.getTask(null, files, diagnostics, options, null, units).call();
                if (!Boolean.TRUE.equals(compiled)) {
                    throw new IllegalStateException("Could not compile " + className + ": " + diagnostics.getDiagnostics());
                }
            } finally {
                files.close();
            }
        }

        private Path classFile(String className) {
            return resolve(className.replace('.', '/') + ".class");
        }

        private Path resolve(String resourcePath) {
            Path path = root;
            if (resourcePath == null || resourcePath.isEmpty()) {
                return path;
            }
            String[] parts = resourcePath.split("/");
            for (int i = 0; i < parts.length; i++) {
                if (!parts[i].isEmpty() && !".".equals(parts[i])) {
                    path = path.resolve(parts[i]);
                }
            }
            return path;
        }

        @Override
        public Enumeration<URL> getResources(String name) throws IOException {
            String path = normalize(name);
            attempts.add(path);
            if (failingDirectories.contains(path)) {
                throw new IOException("simulated classpath listing failure for " + path);
            }
            Path candidate = resolve(path);
            if (Files.isDirectory(candidate)) {
                return Collections.enumeration(Collections.singletonList(candidate.toUri().toURL()));
            }
            if (path.indexOf('.') < 0) {
                return Collections.enumeration(Collections.<URL>emptyList());
            }
            return super.getResources(name);
        }

        @Override
        protected Class<?> findClass(String name) throws ClassNotFoundException {
            Path file = classFile(name);
            if (!Files.isRegularFile(file)) {
                throw new ClassNotFoundException(name);
            }
            try {
                byte[] bytes = Files.readAllBytes(file);
                return defineClass(name, bytes, 0, bytes.length);
            } catch (IOException ex) {
                throw new ClassNotFoundException(name, ex);
            }
        }

        private static String normalize(String name) {
            String path = name.startsWith("/") ? name.substring(1) : name;
            while (path.endsWith("/")) {
                path = path.substring(0, path.length() - 1);
            }
            return path;
        }
    }
}
