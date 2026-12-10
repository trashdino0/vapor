package dev.vapor.pipeline.preprocess;

import dev.vapor.context.Context;
import dev.vapor.context.JarEntry;
import dev.vapor.file.JarIO;
import dev.vapor.pipeline.IPass;
import dev.vapor.tree.JClass;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.tree.ClassNode;

import java.io.IOException;
import java.nio.file.Path;

/**
 * Reads the input jar, parsing class entries into ASM trees and keeping
 * everything else (manifest, services files, directories, nested versioned
 * classes) as raw resources in original order.
 */
public final class JarLoad implements IPass {

    private final Path input;

    public JarLoad(Path input) {
        this.input = input;
    }

    @Override
    public String name() {
        return "JarLoad";
    }

    @Override
    public void run(Context context) throws Exception {
        JarIO.JarContents contents = JarIO.read(input);
        int classes = 0;
        for (JarIO.Entry entry : contents.entries()) {
            context.checkCancelled();
            String name = entry.name();
            if (!entry.directory() && isSignature(name)) {
                throw new IOException("signed jars are not supported: found " + name
                        + "; obfuscation would invalidate the signature. Strip the signature files"
                        + " first, or re-sign the output.");
            }
            if (!entry.directory() && name.equals("module-info.class")) {
                System.err.println("  warn: module-info.class left untouched (renaming disabled for modular jars)");
                context.addEntry(new JarEntry.Resource(name, entry.bytes()));
                continue;
            }
            if (!entry.directory() && name.startsWith("META-INF/versions/") && name.endsWith(".class")) {
                throw new IOException("multi-release jars are not supported yet: found " + name
                        + "; versioned classes would stay unobfuscated and could disagree with the"
                        + " renamed base classes. Unpack the jar or use a single-release build.");
            }
            // META-INF/*, directories and any other non-class payload flow through untouched.
            if (entry.directory() || !name.endsWith(".class") || name.startsWith("META-INF/")) {
                context.addEntry(new JarEntry.Resource(name, entry.bytes()));
                continue;
            }
            ClassNode node = new ClassNode();
            try {
                new ClassReader(entry.bytes()).accept(node, 0);
            } catch (RuntimeException e) {
                throw new IOException("cannot parse class entry " + name + ": " + e.getMessage(), e);
            }
            String expected = node.name + ".class";
            if (!name.equals(expected)) {
                throw new IOException("unsupported class layout: " + name + " declares " + expected
                        + "; nested/fat jars (for example BOOT-INF/classes or WEB-INF/classes)"
                        + " must be unpacked before obfuscation.");
            }
            context.addEntry(new JarEntry.ClassEntry(new JClass(node)));
            classes++;
        }
        if (classes == 0) {
            System.err.println("  warn: no class entries found — is the input really a jar?");
        }
    }

    private static boolean isSignature(String name) {
        if (!name.startsWith("META-INF/")) {
            return false;
        }
        return name.endsWith(".SF") || name.endsWith(".RSA")
                || name.endsWith(".DSA") || name.endsWith(".EC");
    }
}
