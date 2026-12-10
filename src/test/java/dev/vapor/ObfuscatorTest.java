package dev.vapor;

import dev.vapor.config.VaporConfig;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ObfuscatorTest {

    @Test
    void cancelledRunStopsBeforeLoadingAndWritesNothing(@TempDir Path dir) throws Exception {
        Path input = dir.resolve("input.jar");
        Files.write(input, new byte[0]);
        Path output = dir.resolve("output.jar");
        AtomicBoolean cancelled = new AtomicBoolean(true);

        assertThrows(CancellationException.class, () -> Obfuscator.run(new Obfuscator.Request(
                input, output, VaporConfig.defaults(), null, List.of(),
                cancelled::get, null)));
        assertFalse(Files.exists(output));
    }

    @Test
    void inputAndOutputMustDiffer(@TempDir Path dir) throws Exception {
        Path input = dir.resolve("app.jar");
        Files.write(input, new byte[0]);

        assertThrows(IllegalArgumentException.class, () -> Obfuscator.run(new Obfuscator.Request(
                input, input, VaporConfig.defaults(), null, List.of(), null, null)));
    }

    @Test
    void mappingCannotOverwriteInput(@TempDir Path dir) throws Exception {
        Path input = dir.resolve("app.jar");
        byte[] original = "input-jar".getBytes(StandardCharsets.UTF_8);
        Files.write(input, original);
        Path output = dir.resolve("output.jar");

        assertThrows(IllegalArgumentException.class, () -> Obfuscator.run(new Obfuscator.Request(
                input, output, VaporConfig.defaults(), input, List.of(), null, null)));

        assertArrayEquals(original, Files.readAllBytes(input), "mapping validation must not touch the input");
        assertFalse(Files.exists(output));
    }

    @Test
    void outputCannotAliasALibrary(@TempDir Path dir) throws Exception {
        Path input = dir.resolve("app.jar");
        Files.write(input, new byte[0]);
        Path library = dir.resolve("library.jar");
        byte[] libraryBytes = "library".getBytes(StandardCharsets.UTF_8);
        Files.write(library, libraryBytes);

        assertThrows(IllegalArgumentException.class, () -> Obfuscator.run(new Obfuscator.Request(
                input, library, VaporConfig.defaults(), null, List.of(library), null, null)));

        assertArrayEquals(libraryBytes, Files.readAllBytes(library),
                "the library must not be overwritten by output validation");
    }

    @Test
    void failedRunLeavesExistingOutputUntouchedAndCleansTemps(@TempDir Path dir) throws Exception {
        Path input = dir.resolve("signed.jar");
        try (JarOutputStream out = new JarOutputStream(Files.newOutputStream(input))) {
            JarEntry signature = new JarEntry("META-INF/TEST.SF");
            out.putNextEntry(signature);
            out.write("signature".getBytes(StandardCharsets.UTF_8));
            out.closeEntry();
        }

        Path output = dir.resolve("output.jar");
        byte[] existing = "existing-output".getBytes(StandardCharsets.UTF_8);
        Files.write(output, existing);

        assertThrows(IOException.class, () -> Obfuscator.run(new Obfuscator.Request(
                input, output, VaporConfig.defaults(), null, List.of(), null, null)));

        assertArrayEquals(existing, Files.readAllBytes(output),
                "a failed run must leave an existing output untouched");
        try (Stream<Path> files = Files.list(dir)) {
            assertTrue(files.noneMatch(path -> path.getFileName().toString().startsWith(".vapor-")),
                    "transaction temp files leaked after a failed run");
        }
    }

    @Test
    void nestedClassLayoutIsRejected(@TempDir Path dir) throws Exception {
        Path input = dir.resolve("fat.jar");
        byte[] fixture;
        try (var in = ObfuscatorTest.class.getResourceAsStream("ObfuscatorTest.class")) {
            fixture = in.readAllBytes();
        }
        try (JarOutputStream out = new JarOutputStream(Files.newOutputStream(input))) {
            JarEntry entry = new JarEntry("BOOT-INF/classes/dev/vapor/ObfuscatorTest.class");
            out.putNextEntry(entry);
            out.write(fixture);
            out.closeEntry();
        }

        assertThrows(IOException.class, () -> Obfuscator.run(new Obfuscator.Request(
                input, dir.resolve("output.jar"), VaporConfig.defaults(), null, List.of(), null, null)));
        assertFalse(Files.exists(dir.resolve("output.jar")));
    }

    @Test
    void multiReleaseJarIsRejected(@TempDir Path dir) throws Exception {
        Path input = dir.resolve("multi-release.jar");
        try (JarOutputStream out = new JarOutputStream(Files.newOutputStream(input))) {
            JarEntry entry = new JarEntry("META-INF/versions/9/dev/vapor/ObfuscatorTest.class");
            out.putNextEntry(entry);
            out.write(new byte[]{0x01});
            out.closeEntry();
        }

        assertThrows(IOException.class, () -> Obfuscator.run(new Obfuscator.Request(
                input, dir.resolve("output.jar"), VaporConfig.defaults(), null, List.of(), null, null)));
        assertFalse(Files.exists(dir.resolve("output.jar")));
    }

    @Test
    void successfulRunReplacesOutputAndMapping(@TempDir Path dir) throws Exception {
        Path input = dir.resolve("empty.jar");
        try (JarOutputStream ignored = new JarOutputStream(Files.newOutputStream(input))) {
            // A valid empty archive exercises the write/transaction path without fixtures.
        }
        Path output = dir.resolve("output.jar");
        Path mapping = dir.resolve("mapping.txt");
        Files.write(output, "old-output".getBytes(StandardCharsets.UTF_8));
        Files.writeString(mapping, "old-mapping", StandardCharsets.UTF_8);

        Obfuscator.run(new Obfuscator.Request(
                input, output, VaporConfig.defaults(), mapping, List.of(), null, null));

        assertTrue(Files.size(output) > 0, "successful run must replace the output");
        assertTrue(Files.exists(mapping), "successful run must write the mapping");
        try (Stream<Path> files = Files.list(dir)) {
            assertTrue(files.noneMatch(path -> path.getFileName().toString().startsWith(".vapor-")),
                    "transaction temp files leaked after a successful run");
        }
    }

    @Test
    void configRoundTripsThroughJson(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("config.json");
        VaporConfig original = VaporConfig.defaults();
        original.seed = 0x5EEDL;
        original.failsafe = false;
        original.watermark = "build-42";
        original.keep = List.of("com.example.api.*", "com.example.Plugin");
        original.transformers.flowFlatten = false;
        original.transformers.stripSignatures = false;
        original.strings.minLength = 5;
        original.strings.polymorphic = false;
        original.hardening.maxOverhead = 1.5;
        original.hardening.deadBranchesPerMethod = 7;
        original.hardening.flowSplitsPerMethod = 9;
        original.hardening.flattenMaxBlocks = 64;
        original.save(file);
        assertTrue(Files.isRegularFile(file));

        VaporConfig loaded = VaporConfig.load(file);
        assertEquals(original.seed, loaded.seed);
        assertEquals(original.failsafe, loaded.failsafe);
        assertEquals(original.watermark, loaded.watermark);
        assertEquals(original.keep, loaded.keep);
        assertEquals(original.transformers.flowFlatten, loaded.transformers.flowFlatten);
        assertEquals(original.transformers.stripSignatures, loaded.transformers.stripSignatures);
        assertEquals(original.strings.minLength, loaded.strings.minLength);
        assertEquals(original.strings.polymorphic, loaded.strings.polymorphic);
        assertEquals(original.hardening.maxOverhead, loaded.hardening.maxOverhead);
        assertEquals(original.hardening.deadBranchesPerMethod, loaded.hardening.deadBranchesPerMethod);
        assertEquals(original.hardening.flowSplitsPerMethod, loaded.hardening.flowSplitsPerMethod);
        assertEquals(original.hardening.flattenMaxBlocks, loaded.hardening.flattenMaxBlocks);
    }
}
