package com.skarm.launcher.bootstrap;

import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassHierarchyResolver;
import java.lang.classfile.ClassTransform;
import java.lang.classfile.CodeBuilder;
import java.lang.classfile.CodeElement;
import java.lang.classfile.CodeTransform;
import java.lang.classfile.Opcode;
import java.lang.classfile.instruction.ReturnInstruction;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.MethodTypeDesc;

/** Bytecode rewrites of game classes: the place hook, and constructors that refuse to run. */
final class PlaceInstrumenter {

    private static final ClassDesc HOOK = ClassDesc.of(PlaceHook.class.getName());
    private static final MethodTypeDesc HOOK_TYPE = MethodTypeDesc.of(ConstantDescs.CD_void, ConstantDescs.CD_Object);

    private PlaceInstrumenter() {}

    static byte[] instrumentConstructors(byte[] classBytes, ClassLoader supers) {
        ClassFile cf = ClassFile.of(ClassFile.ClassHierarchyResolverOption.of(
            ClassHierarchyResolver.ofResourceParsing(supers).orElse(ClassHierarchyResolver.defaultResolver())));
        CodeTransform inject = (builder, element) -> {
            if (element instanceof ReturnInstruction r && r.opcode() == Opcode.RETURN) {
                builder.aload(0).invokestatic(HOOK, "placed", HOOK_TYPE);
            }
            builder.with(element);
        };
        return cf.transformClass(cf.parse(classBytes), ClassTransform.transformingMethodBodies(
            method -> method.methodName().equalsString("<init>"), inject));
    }

    /** Every constructor throws a plain RuntimeException, an Exception the game catches (a failed class init is an Error it does not). */
    static byte[] failConstructors(byte[] classBytes, ClassLoader supers, String message) {
        ClassFile cf = ClassFile.of(ClassFile.ClassHierarchyResolverOption.of(
            ClassHierarchyResolver.ofResourceParsing(supers).orElse(ClassHierarchyResolver.defaultResolver())));
        ClassDesc exception = ClassDesc.of("java.lang.RuntimeException");
        CodeTransform fail = new CodeTransform() {
            @Override
            public void atStart(CodeBuilder builder) {
                builder.new_(exception).dup().ldc(message)
                    .invokespecial(exception, "<init>", MethodTypeDesc.of(ConstantDescs.CD_void, ConstantDescs.CD_String))
                    .athrow();
            }

            @Override
            public void accept(CodeBuilder builder, CodeElement element) {}
        };
        return cf.transformClass(cf.parse(classBytes), ClassTransform.transformingMethodBodies(
            method -> method.methodName().equalsString("<init>"), fail));
    }
}
