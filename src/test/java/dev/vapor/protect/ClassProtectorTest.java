package dev.vapor.protect;

import dev.vapor.config.VaporConfig;
import dev.vapor.context.Context;
import dev.vapor.context.JarEntry;
import dev.vapor.tree.JClass;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.ClassNode;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.jar.Attributes;
import java.util.jar.Manifest;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ClassProtectorTest {

    private static final String NAME = "a";
    private static final byte[] PLAIN = "class a { int x = 42; }".getBytes(StandardCharsets.UTF_8);

    @Test
    void checksumHeaderIsDeterministicAndHidesPlaintext() {
        byte[] first = ClassProtector.encrypt(PLAIN, NAME, 0x1020304050607080L, true);
        byte[] second = ClassProtector.encrypt(PLAIN, NAME, 0x1020304050607080L, true);

        assertArrayEquals(first, second, "encryption must be deterministic");
        assertEquals('V', first[0]);
        assertEquals('P', first[1]);
        assertEquals('0', first[2]);
        assertEquals('1', first[3]);
        assertEquals(PLAIN.length + 8, first.length);
        assertFalse(indexOf(first, PLAIN), "plaintext leaked into checksum header payload");
    }

    @Test
    void checksumCanBeDisabled() {
        byte[] encrypted = ClassProtector.encrypt(PLAIN, NAME, 1L, false);
        assertEquals('0', encrypted[3]);
        assertEquals(PLAIN.length + 4, encrypted.length);
        assertFalse(indexOf(encrypted, PLAIN), "plaintext leaked into header-only payload");
    }

    @Test
    void modularJarsAreLeftUnprotected() throws Exception {
        VaporConfig config = VaporConfig.defaults();
        config.protection.encryptClasses = true;

        try (Context context = new Context(null, null, List.of())) {
            context.addEntry(new JarEntry.Resource("META-INF/MANIFEST.MF", manifestBytes("fixture.Main")));
            context.addEntry(new JarEntry.Resource("module-info.class", new byte[]{0}));
            context.addEntry(new JarEntry.ClassEntry(new JClass(mainClass())));
            // The loader cannot serve a modular jar: module-info.class is a
            // resource, not a parsed class, so the check must use the resource map.
            assertNull(ClassProtector.prepare(context, config));
        }
    }

    @Test
    void differentClassesProduceDifferentCiphertext() {
        byte[] a = ClassProtector.encrypt(PLAIN, "a", 7L, true);
        byte[] b = ClassProtector.encrypt(PLAIN, "b", 7L, true);
        assertFalse(Arrays.equals(Arrays.copyOfRange(a, 8, a.length),
                Arrays.copyOfRange(b, 8, b.length)));
    }

    private static byte[] manifestBytes(String main) throws Exception {
        Manifest manifest = new Manifest();
        Attributes attributes = manifest.getMainAttributes();
        attributes.put(Attributes.Name.MANIFEST_VERSION, "1.0");
        attributes.put(Attributes.Name.MAIN_CLASS, main);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        manifest.write(out);
        return out.toByteArray();
    }

    private static ClassNode mainClass() {
        ClassNode node = new ClassNode();
        node.version = Opcodes.V1_8;
        node.access = Opcodes.ACC_PUBLIC | Opcodes.ACC_SUPER;
        node.name = "fixture/Main";
        node.superName = "java/lang/Object";
        return node;
    }

    private static boolean indexOf(byte[] haystack, byte[] needle) {
        outer:
        for (int i = 0; i + needle.length <= haystack.length; i++) {
            for (int j = 0; j < needle.length; j++) {
                if (haystack[i + j] != needle[j]) {
                    continue outer;
                }
            }
            return true;
        }
        return false;
    }
}
