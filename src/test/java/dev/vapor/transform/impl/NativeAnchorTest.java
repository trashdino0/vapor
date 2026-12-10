package dev.vapor.transform.impl;

import dev.vapor.config.VaporConfig;
import dev.vapor.context.Context;
import dev.vapor.context.JarEntry;
import dev.vapor.tree.JClass;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.MethodNode;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

class NativeAnchorTest {

    @Test
    void classesWithNativeMethodsKeepTheirNamesAndMembers() throws Exception {
        VaporConfig config = new VaporConfig();
        config.failsafe = false;

        try (Context context = new Context(null, null, List.of())) {
            ClassNode nativeHost = host("dev/vapor/testing/NativeHost");
            nativeHost.methods.add(method("nativeCall", Opcodes.ACC_PUBLIC | Opcodes.ACC_NATIVE, false));
            nativeHost.methods.add(method("helper", Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, true));
            JClass nativeClass = new JClass(nativeHost);
            context.addEntry(new JarEntry.ClassEntry(nativeClass));

            ClassNode plainHost = host("dev/vapor/testing/PlainHost");
            plainHost.methods.add(method("helper", Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, true));
            JClass plainClass = new JClass(plainHost);
            context.addEntry(new JarEntry.ClassEntry(plainClass));

            new Renamer(config).run(context);

            assertEquals("dev/vapor/testing/NativeHost", nativeClass.name(),
                    "JNI binds to the class name, so native classes must stay stable");
            assertEquals("nativeCall", context.mappings().mappedMethod("nativeCall", "()V"));
            assertEquals("helper", context.mappings().mappedMethod("helper", "()V"));
            assertNotEquals("dev/vapor/testing/PlainHost", plainClass.name(),
                    "classes without native methods should keep being renamed");
        }
    }

    private static ClassNode host(String name) {
        ClassNode node = new ClassNode();
        node.version = Opcodes.V1_8;
        node.access = Opcodes.ACC_PUBLIC | Opcodes.ACC_SUPER;
        node.name = name;
        node.superName = "java/lang/Object";
        return node;
    }

    private static MethodNode method(String name, int access, boolean body) {
        MethodNode method = new MethodNode(Opcodes.ASM9, access, name, "()V", null, null);
        if (body) {
            method.instructions.add(new InsnNode(Opcodes.RETURN));
        }
        return method;
    }
}
