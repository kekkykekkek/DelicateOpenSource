package dev.delicate.plugin.guard

import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Opcodes
import org.objectweb.asm.tree.AbstractInsnNode
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.FrameNode
import org.objectweb.asm.tree.InsnList
import org.objectweb.asm.tree.InsnNode
import org.objectweb.asm.tree.JumpInsnNode
import org.objectweb.asm.tree.LabelNode
import org.objectweb.asm.tree.LookupSwitchInsnNode
import org.objectweb.asm.tree.MethodInsnNode
import org.objectweb.asm.tree.MethodNode
import org.objectweb.asm.tree.MultiANewArrayInsnNode
import org.objectweb.asm.tree.TableSwitchInsnNode
import org.objectweb.asm.tree.VarInsnNode

/**
 * Adds [GuardHooks] calls to verified classes:
 * - tick on method entry, backward jumps, handlers
 * - kill rethrow before every handler
 * - size check before every array allocation
 */
object Instrumenter {
    private const val HOOKS = GuardHooks.INTERNAL

    fun instrument(bytes: ByteArray): ByteArray {
        val node = ClassNode()
        ClassReader(bytes).accept(node, ClassReader.EXPAND_FRAMES)
        for (method in node.methods) if (method.instructions.size() > 0) instrument(method)
        // - Only trampolines branch, and they carry their own frames
        val writer = ClassWriter(ClassWriter.COMPUTE_MAXS)
        node.accept(writer)
        return writer.toByteArray()
    }

    private fun instrument(method: MethodNode) {
        val insns = method.instructions
        val index = HashMap<AbstractInsnNode, Int>()
        insns.forEachIndexed { i, insn -> index[insn] = i }

        val backward = ArrayList<AbstractInsnNode>()
        val arrays = ArrayList<AbstractInsnNode>()
        for (insn in insns) {
            val targets =
                when (insn) {
                    is JumpInsnNode -> listOf(insn.label)
                    is TableSwitchInsnNode -> insn.labels + insn.dflt
                    is LookupSwitchInsnNode -> insn.labels + insn.dflt
                    else -> emptyList()
                }
            if (targets.any { index.getValue(it) <= index.getValue(insn) }) backward += insn
            if (insn.opcode == Opcodes.NEWARRAY || insn.opcode == Opcodes.ANEWARRAY || insn.opcode == Opcodes.MULTIANEWARRAY) {
                arrays += insn
            }
        }

        for (insn in backward) insns.insertBefore(insn, tick())
        for (insn in arrays) {
            if (insn is MultiANewArrayInsnNode) {
                insns.insertBefore(insn, checkDims(insn.dims, method.maxLocals))
                method.maxLocals += insn.dims
            } else {
                insns.insertBefore(insn, hook("arraySize", "(I)I"))
            }
        }
        // - Trampolines sit after all code, outside every try range
        val trampolines = HashMap<LabelNode, LabelNode>()
        for (block in method.tryCatchBlocks) {
            block.handler = trampolines.getOrPut(block.handler) { trampoline(insns, block.handler) }
        }
        insns.insertBefore(firstReal(insns.first), tick())
    }

    private fun trampoline(
        insns: InsnList,
        handler: LabelNode,
    ): LabelNode {
        val frame = frameAt(handler) ?: error("handler without a stack map frame")
        val entry = LabelNode()
        insns.add(entry)
        insns.add(FrameNode(Opcodes.F_NEW, frame.local.size, frame.local.toTypedArray(), frame.stack.size, frame.stack.toTypedArray()))
        insns.add(handlerGuard())
        insns.add(JumpInsnNode(Opcodes.GOTO, handler))
        return entry
    }

    private fun frameAt(label: LabelNode): FrameNode? {
        var insn: AbstractInsnNode? = label
        while (insn != null && insn.opcode < 0) {
            if (insn is FrameNode) return insn
            insn = insn.next
        }
        return null
    }

    private fun firstReal(from: AbstractInsnNode): AbstractInsnNode {
        var insn: AbstractInsnNode = from
        while (insn.opcode < 0) insn = insn.next
        return insn
    }

    private fun hook(
        name: String,
        desc: String,
    ) = MethodInsnNode(Opcodes.INVOKESTATIC, HOOKS, name, desc, false)

    private fun tick() = InsnList().apply { add(hook("tick", "()V")) }

    private fun handlerGuard() = InsnList().apply {
        add(InsnNode(Opcodes.DUP))
        add(hook("rethrowIfKilled", "(Ljava/lang/Throwable;)V"))
        add(hook("tick", "()V"))
    }

    /** - Dimensions move into fresh locals, get checked, come back */
    private fun checkDims(
        dims: Int,
        base: Int,
    ) = InsnList().apply {
        for (i in dims - 1 downTo 0) add(VarInsnNode(Opcodes.ISTORE, base + i))
        add(InsnNode(Opcodes.LCONST_1))
        for (i in 0 until dims) {
            add(VarInsnNode(Opcodes.ILOAD, base + i))
            add(hook("arrayDim", "(JI)J"))
        }
        add(InsnNode(Opcodes.POP2))
        for (i in 0 until dims) add(VarInsnNode(Opcodes.ILOAD, base + i))
    }
}
