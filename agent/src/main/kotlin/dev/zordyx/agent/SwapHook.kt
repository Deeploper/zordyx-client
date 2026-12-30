package dev.zordyx.agent

import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassVisitor
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Label
import org.objectweb.asm.MethodVisitor
import org.objectweb.asm.Opcodes
import java.lang.instrument.ClassFileTransformer
import java.lang.instrument.Instrumentation
import java.security.ProtectionDomain
import java.util.function.LongConsumer

/**
 * Dynamically instruments `org.lwjgl.glfw.GLFW.glfwSwapBuffers(long)` to invoke
 * a bootstrap-visible `LongConsumer` stored under the system property
 * `zordyx.swapHook`. Using `java.base` types avoids any classloader mismatch
 * between the agent's app classloader and Fabric's KnotClassLoader.
 */
object SwapHook {
    const val HOOK_PROPERTY = "zordyx.swapHook"
    private const val INSTALLED_PROPERTY = "zordyx.swapHookInstalled"
    private const val TARGET_INTERNAL = "org/lwjgl/glfw/GLFW"
    private const val TARGET_CLASS = "org.lwjgl.glfw.GLFW"

    /**
     * Installs the `glfwSwapBuffers` bytecode hook once and binds [callback].
     * Re-injecting only swaps the active callback without re-transforming GLFW.
     */
    fun install(instrumentation: Instrumentation, callback: LongConsumer): ClassLoader {
        val glfwClass = findGlfwClass(instrumentation)
            ?: throw IllegalStateException(
                "org.lwjgl.glfw.GLFW is not loaded yet. Make sure Minecraft is fully loaded before injecting."
            )

        System.getProperties()[HOOK_PROPERTY] = callback

        if (System.getProperty(INSTALLED_PROPERTY) != "true") {
            val transformer = object : ClassFileTransformer {
                override fun transform(
                    loader: ClassLoader?,
                    className: String?,
                    classBeingRedefined: Class<*>?,
                    protectionDomain: ProtectionDomain?,
                    classfileBuffer: ByteArray
                ): ByteArray? {
                    if (className != TARGET_INTERNAL) return null
                    return instrumentGlfw(classfileBuffer)
                }
            }

            instrumentation.addTransformer(transformer, true)
            try {
                instrumentation.retransformClasses(glfwClass)
                System.setProperty(INSTALLED_PROPERTY, "true")
                PlaceholderAgent.log("Hooked $TARGET_CLASS.glfwSwapBuffers(long)")
            } finally {
                instrumentation.removeTransformer(transformer)
            }
        } else {
            PlaceholderAgent.log("Rebound existing $TARGET_CLASS.glfwSwapBuffers hook")
        }

        return glfwClass.classLoader ?: ClassLoader.getSystemClassLoader()
    }

    fun clearCallback() {
        System.getProperties().remove(HOOK_PROPERTY)
    }

    private fun findGlfwClass(instrumentation: Instrumentation): Class<*>? {
        for (loaded in instrumentation.allLoadedClasses) {
            if (loaded.name == TARGET_CLASS) return loaded
        }
        return null
    }

    private fun instrumentGlfw(classfileBuffer: ByteArray): ByteArray {
        val reader = ClassReader(classfileBuffer)
        val writer = ClassWriter(reader, ClassWriter.COMPUTE_MAXS)
        val visitor = object : ClassVisitor(Opcodes.ASM9, writer) {
            override fun visitMethod(
                access: Int,
                name: String,
                descriptor: String,
                signature: String?,
                exceptions: Array<out String>?
            ): MethodVisitor {
                val mv = super.visitMethod(access, name, descriptor, signature, exceptions)
                if (name == "glfwSwapBuffers" && descriptor == "(J)V" && (access and Opcodes.ACC_STATIC) != 0) {
                    return object : MethodVisitor(Opcodes.ASM9, mv) {
                        override fun visitCode() {
                            super.visitCode()
                            val skipLabel = Label()
                            val doneLabel = Label()

                            // Object hook = System.getProperties().get("zordyx.swapHook");
                            super.visitMethodInsn(
                                Opcodes.INVOKESTATIC,
                                "java/lang/System",
                                "getProperties",
                                "()Ljava/util/Properties;",
                                false
                            )
                            super.visitLdcInsn(HOOK_PROPERTY)
                            super.visitMethodInsn(
                                Opcodes.INVOKEVIRTUAL,
                                "java/util/Properties",
                                "get",
                                "(Ljava/lang/Object;)Ljava/lang/Object;",
                                false
                            )
                            // if (hook instanceof LongConsumer) ((LongConsumer) hook).accept(window);
                            super.visitInsn(Opcodes.DUP)
                            super.visitTypeInsn(Opcodes.INSTANCEOF, "java/util/function/LongConsumer")
                            super.visitJumpInsn(Opcodes.IFEQ, skipLabel)
                            super.visitTypeInsn(Opcodes.CHECKCAST, "java/util/function/LongConsumer")
                            super.visitVarInsn(Opcodes.LLOAD, 0)
                            super.visitMethodInsn(
                                Opcodes.INVOKEINTERFACE,
                                "java/util/function/LongConsumer",
                                "accept",
                                "(J)V",
                                true
                            )
                            super.visitJumpInsn(Opcodes.GOTO, doneLabel)

                            super.visitLabel(skipLabel)
                            super.visitFrame(Opcodes.F_SAME1, 0, null, 1, arrayOf<Any>("java/lang/Object"))
                            super.visitInsn(Opcodes.POP)

                            super.visitLabel(doneLabel)
                            super.visitFrame(Opcodes.F_SAME, 0, null, 0, null)
                        }
                    }
                }
                return mv
            }
        }
        reader.accept(visitor, 0)
        return writer.toByteArray()
    }
}
