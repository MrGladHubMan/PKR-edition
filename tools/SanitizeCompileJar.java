import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.Enumeration;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.jar.JarOutputStream;
import org.objectweb.asm.AnnotationVisitor;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

// Strips mismatched Java 8 enum parameter annotations from MC 1.16.5 jars (e.g. TextFormatting)
// so javac 17 --release 8 can compile against them. Only writes to build/compile-cp/.
public final class SanitizeCompileJar {
    public static void main(String[] args) throws Exception {
        if (args.length != 2) {
            System.err.println("Usage: SanitizeCompileJar <input.jar> <output.jar>");
            System.exit(2);
        }
        File inFile = new File(args[0]);
        File outFile = new File(args[1]);
        File parent = outFile.getParentFile();
        if (parent != null && !parent.exists()) {
            parent.mkdirs();
        }

        int count = 0;
        try (JarFile jf = new JarFile(inFile);
             JarOutputStream jos = new JarOutputStream(new FileOutputStream(outFile))) {
            Enumeration<JarEntry> entries = jf.entries();
            while (entries.hasMoreElements()) {
                JarEntry entry = entries.nextElement();
                String name = entry.getName();
                if (entry.isDirectory() || name.startsWith("META-INF/") || !name.endsWith(".class")) {
                    continue;
                }
                byte[] cleaned = stripParamAnnotations(readAll(jf.getInputStream(entry)));
                jos.putNextEntry(new JarEntry(name));
                jos.write(cleaned);
                jos.closeEntry();
                count++;
            }
        }
        System.out.println("Prepared " + outFile.getName() + " (" + count + " classes)");
    }

    private static byte[] stripParamAnnotations(byte[] classBytes) {
        ClassReader reader = new ClassReader(classBytes);
        ClassWriter writer = new ClassWriter(0);
        reader.accept(new ClassVisitor(Opcodes.ASM9, writer) {
            @Override
            public MethodVisitor visitMethod(int access, String name, String descriptor, String signature, String[] exceptions) {
                MethodVisitor mv = super.visitMethod(access, name, descriptor, signature, exceptions);
                return new MethodVisitor(Opcodes.ASM9, mv) {
                    @Override
                    public void visitAnnotableParameterCount(int parameterCount, boolean visible) {
                    }

                    @Override
                    public AnnotationVisitor visitParameterAnnotation(int parameter, String descriptor, boolean visible) {
                        return null;
                    }
                };
            }
        }, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        return writer.toByteArray();
    }

    private static byte[] readAll(InputStream is) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = is.read(buf)) >= 0) {
            out.write(buf, 0, n);
        }
        return out.toByteArray();
    }
}
