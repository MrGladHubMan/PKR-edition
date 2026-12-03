package com.pkr.pkredition.test;

import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import org.objectweb.asm.AnnotationVisitor;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.FieldVisitor;
import org.objectweb.asm.Handle;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;

// Walks every class in the mod jar with ASM and checks all class/method/field refs against the MC/Forge SRG jars
public final class BytecodeVerifierTest {
    private static final int ASM_API = Opcodes.ASM9;

    private static final class ClassMeta {
        final String internalName;
        final int access;
        final String superName;
        final String[] interfaces;
        final Map<String, Integer> methods = new HashMap<>(); // name + desc -> access
        final Map<String, Integer> fields = new HashMap<>();  // name + desc -> access

        ClassMeta(String internalName, int access, String superName, String[] interfaces) {
            this.internalName = internalName;
            this.access = access;
            this.superName = superName;
            this.interfaces = interfaces != null ? interfaces : new String[0];
        }
    }

    private final Map<String, ClassMeta> index = new HashMap<>();
    private final List<String> errors = new ArrayList<>();
    private int classesChecked = 0;
    private int methodRefsChecked = 0;
    private int fieldRefsChecked = 0;
    private int typeRefsChecked = 0;

    public static void main(String[] args) throws Exception {
        if (args.length < 2) {
            System.err.println("Usage: BytecodeVerifierTest <mod-jar-path> <classpath-jar-1> [classpath-jar-2 ...]");
            System.exit(2);
        }

        File modJar = new File(args[0]);
        if (!modJar.isFile()) {
            throw new IllegalArgumentException("Mod JAR not found: " + modJar);
        }

        List<File> cpJars = new ArrayList<>();
        cpJars.add(modJar);
        for (int i = 1; i < args.length; i++) {
            File f = new File(args[i]);
            if (!f.isFile()) {
                throw new IllegalArgumentException("Classpath JAR not found: " + f);
            }
            cpJars.add(f);
        }

        BytecodeVerifierTest verifier = new BytecodeVerifierTest();
        verifier.indexJars(cpJars);
        verifier.verifyModJar(modJar);
        verifier.verifyReflectiveTargets();

        System.out.println("Bytecode check: " + modJar.getName()
                + " | classes=" + verifier.classesChecked
                + " | methods=" + verifier.methodRefsChecked
                + " | fields=" + verifier.fieldRefsChecked
                + " | types=" + verifier.typeRefsChecked
                + " | indexed=" + verifier.index.size()
                + " | errors=" + verifier.errors.size());

        if (!verifier.errors.isEmpty()) {
            for (String err : verifier.errors) {
                System.err.println("[BYTECODE ERROR] " + err);
            }
            System.exit(1);
        }
        System.out.println("[PASS] 0 unresolved classes, methods, fields, or access mismatches!");
    }

    private void indexJars(List<File> jars) throws Exception {
        // Respect jar precedence: earlier jars override later jars (e.g., forge-client overrides vanilla-srg)
        for (File jar : jars) {
            try (JarFile jf = new JarFile(jar)) {
                Enumeration<JarEntry> entries = jf.entries();
                while (entries.hasMoreElements()) {
                    JarEntry entry = entries.nextElement();
                    String name = entry.getName();
                    if (!name.endsWith(".class") || name.equals("module-info.class") || name.endsWith("/module-info.class")) {
                        continue;
                    }
                    String internalName = name.substring(0, name.length() - 6);
                    if (index.containsKey(internalName)) {
                        continue;
                    }
                    byte[] bytes = readAll(jf.getInputStream(entry));
                    ClassMeta meta = parseMeta(bytes);
                    index.put(meta.internalName, meta);
                }
            }
        }
    }

    private ClassMeta parseMeta(byte[] classBytes) {
        final ClassMeta[] holder = new ClassMeta[1];
        ClassReader reader = new ClassReader(classBytes);
        reader.accept(new ClassVisitor(ASM_API) {
            @Override
            public void visit(int version, int access, String name, String signature, String superName, String[] interfaces) {
                holder[0] = new ClassMeta(name, access, superName, interfaces);
            }

            @Override
            public FieldVisitor visitField(int access, String name, String descriptor, String signature, Object value) {
                holder[0].fields.put(name + ":" + descriptor, access);
                return null;
            }

            @Override
            public MethodVisitor visitMethod(int access, String name, String descriptor, String signature, String[] exceptions) {
                holder[0].methods.put(name + descriptor, access);
                return null;
            }
        }, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        return holder[0];
    }

    private ClassMeta resolveClass(String internalName) {
        if (internalName == null) {
            return null;
        }
        if (internalName.startsWith("[")) {
            return resolveClass("java/lang/Object");
        }
        ClassMeta cached = index.get(internalName);
        if (cached != null) {
            return cached;
        }
        // Fallback to JDK system classloader for java/*, javax/*, etc.
        String resourcePath = internalName + ".class";
        try (InputStream is = ClassLoader.getSystemResourceAsStream(resourcePath)) {
            if (is != null) {
                ClassMeta meta = parseMeta(readAll(is));
                index.put(internalName, meta);
                return meta;
            }
        } catch (Exception ignored) {
            // fall through
        }
        return null;
    }

    private void verifyModJar(File modJar) throws Exception {
        Set<String> requiredResources = new HashSet<>(Arrays.asList(
                "META-INF/mods.toml",
                "META-INF/MANIFEST.MF",
                "pack.mcmeta",
                "assets/pkredition/lang/en_us.json",
                "assets/pkredition/lang/th_th.json"
        ));
        Set<String> foundResources = new HashSet<>();

        try (JarFile jf = new JarFile(modJar)) {
            Enumeration<JarEntry> entries = jf.entries();
            while (entries.hasMoreElements()) {
                JarEntry entry = entries.nextElement();
                String name = entry.getName();
                if (requiredResources.contains(name)) {
                    foundResources.add(name);
                    byte[] raw = readAll(jf.getInputStream(entry));
                    verifyResource(name, raw);
                }
                if (name.endsWith(".class")) {
                    byte[] bytes = readAll(jf.getInputStream(entry));
                    auditClassBytes(name, bytes);
                }
            }
        }

        for (String req : requiredResources) {
            if (!foundResources.contains(req)) {
                errors.add("Missing required resource in JAR: " + req);
            }
        }
        if (classesChecked == 0) {
            errors.add("No .class files found in mod JAR!");
        }
    }

    private void verifyResource(String name, byte[] raw) {
        if (raw.length >= 3 && (raw[0] & 0xFF) == 0xEF && (raw[1] & 0xFF) == 0xBB && (raw[2] & 0xFF) == 0xBF) {
            errors.add("Resource contains UTF-8 BOM (must be UTF-8 without BOM): " + name);
        }
        String text = new String(raw, StandardCharsets.UTF_8);
        if (name.endsWith(".json") || name.equals("pack.mcmeta")) {
            try {
                JsonElement el = new JsonParser().parse(text);
                if (el == null || !el.isJsonObject()) {
                    errors.add("JSON resource is not an object: " + name);
                }
            } catch (RuntimeException ex) {
                errors.add("Invalid JSON in " + name + ": " + ex.getMessage());
            }
        }
        if (name.equals("META-INF/mods.toml")) {
            if (!text.contains("modId=\"pkredition\"") || !text.contains("displayName=\"PKR edition\"")
                    || !text.contains("version=\"1.0.3\"") || !text.contains("clientSideOnly=true")) {
                errors.add("META-INF/mods.toml missing required pkredition 1.0.3 metadata fields!");
            }
        }
        if (name.endsWith("en_us.json") || name.endsWith("th_th.json")) {
            if (!text.contains("pkredition.update.staged") || !text.contains("pkredition.update.available")) {
                errors.add("Lang file missing required update translation keys: " + name);
            }
        }
    }

    private void auditClassBytes(String entryName, byte[] bytes) {
        classesChecked++;
        ClassReader reader = new ClassReader(bytes);
        reader.accept(new ClassVisitor(ASM_API) {
            private String currentClass;
            private boolean isEntryPoint;

            @Override
            public void visit(int version, int access, String name, String signature, String superName, String[] interfaces) {
                currentClass = name;
                isEntryPoint = name.equals("com/pkr/pkredition/PkrEditionMod");
                int major = version & 0xFFFF;
                if (major > 52) {
                    errors.add(name + ": class version " + major + " > 52 (Java 8 required for MC 1.16.5!)");
                }
                checkClassExists(name, "superclass", superName);
                if (interfaces != null) {
                    for (String iface : interfaces) {
                        checkClassExists(name, "interface", iface);
                    }
                }
            }

            @Override
            public AnnotationVisitor visitAnnotation(String descriptor, boolean visible) {
                checkDescriptorTypes(currentClass, "class-annotation", descriptor);
                return null;
            }

            @Override
            public FieldVisitor visitField(int access, String name, String descriptor, String signature, Object value) {
                checkDescriptorTypes(currentClass, "field " + name, descriptor);
                return null;
            }

            @Override
            public MethodVisitor visitMethod(int access, String methodName, String descriptor, String signature, String[] exceptions) {
                checkDescriptorTypes(currentClass, "method " + methodName, descriptor);
                if (exceptions != null) {
                    for (String ex : exceptions) {
                        checkClassExists(currentClass, "throws", ex);
                    }
                }
                return new MethodVisitor(ASM_API) {
                    @Override
                    public AnnotationVisitor visitAnnotation(String desc, boolean visible) {
                        checkDescriptorTypes(currentClass + "." + methodName, "method-annotation", desc);
                        return null;
                    }

                    @Override
                    public void visitTypeInsn(int opcode, String type) {
                        checkClassExists(currentClass + "." + methodName, "type-insn", type);
                        checkServerSafety(type);
                    }

                    @Override
                    public void visitLdcInsn(Object value) {
                        if (value instanceof Type) {
                            checkType(currentClass + "." + methodName, "ldc-type", (Type) value);
                        }
                    }

                    @Override
                    public void visitFieldInsn(int opcode, String owner, String name, String desc) {
                        fieldRefsChecked++;
                        checkServerSafety(owner);
                        checkDescriptorTypes(currentClass + "." + methodName, "field-ref " + owner + "." + name, desc);
                        boolean isStatic = (opcode == Opcodes.GETSTATIC || opcode == Opcodes.PUTSTATIC);
                        verifyFieldReference(currentClass + "." + methodName, owner, name, desc, isStatic);
                    }

                    @Override
                    public void visitMethodInsn(int opcode, String owner, String name, String desc, boolean isInterface) {
                        methodRefsChecked++;
                        checkServerSafety(owner);
                        checkDescriptorTypes(currentClass + "." + methodName, "method-ref " + owner + "." + name, desc);
                        boolean isStatic = (opcode == Opcodes.INVOKESTATIC);
                        verifyMethodReference(currentClass + "." + methodName, owner, name, desc, isStatic);
                    }

                    @Override
                    public void visitInvokeDynamicInsn(String name, String desc, Handle bsm, Object... bsmArgs) {
                        checkDescriptorTypes(currentClass + "." + methodName, "indy " + name, desc);
                        verifyHandle(currentClass + "." + methodName, bsm);
                        if (bsmArgs != null) {
                            for (Object arg : bsmArgs) {
                                if (arg instanceof Handle) {
                                    verifyHandle(currentClass + "." + methodName, (Handle) arg);
                                } else if (arg instanceof Type) {
                                    checkType(currentClass + "." + methodName, "indy-arg", (Type) arg);
                                }
                            }
                        }
                    }
                };
            }

            private void checkServerSafety(String owner) {
                if (isEntryPoint && owner != null && owner.startsWith("net/minecraft/client/")) {
                    errors.add("PkrEditionMod directly references client-only class: " + owner);
                }
            }
        }, 0);
    }

    private void verifyHandle(String site, Handle h) {
        int tag = h.getTag();
        if (tag == Opcodes.H_GETFIELD || tag == Opcodes.H_PUTFIELD) {
            fieldRefsChecked++;
            verifyFieldReference(site, h.getOwner(), h.getName(), h.getDesc(), false);
        } else if (tag == Opcodes.H_GETSTATIC || tag == Opcodes.H_PUTSTATIC) {
            fieldRefsChecked++;
            verifyFieldReference(site, h.getOwner(), h.getName(), h.getDesc(), true);
        } else {
            methodRefsChecked++;
            boolean isStatic = (tag == Opcodes.H_INVOKESTATIC);
            verifyMethodReference(site, h.getOwner(), h.getName(), h.getDesc(), isStatic);
        }
    }

    private void checkDescriptorTypes(String site, String kind, String descriptor) {
        Type t = Type.getType(descriptor);
        checkType(site, kind, t);
    }

    private void checkType(String site, String kind, Type type) {
        if (type.getSort() == Type.METHOD) {
            checkType(site, kind, type.getReturnType());
            for (Type arg : type.getArgumentTypes()) {
                checkType(site, kind, arg);
            }
        } else if (type.getSort() == Type.ARRAY) {
            checkType(site, kind, type.getElementType());
        } else if (type.getSort() == Type.OBJECT) {
            checkClassExists(site, kind, type.getInternalName());
        }
    }

    private void checkClassExists(String site, String kind, String internalName) {
        if (internalName == null) {
            return;
        }
        typeRefsChecked++;
        String target = internalName;
        if (target.startsWith("[")) {
            Type t = Type.getType(target);
            checkType(site, kind, t);
            return;
        }
        if (resolveClass(target) == null) {
            errors.add(site + " (" + kind + "): unresolved class " + target);
        }
    }

    private void verifyFieldReference(String site, String owner, String name, String desc, boolean expectStatic) {
        ClassMeta start = resolveClass(owner);
        if (start == null) {
            errors.add(site + ": unresolved field owner " + owner + "." + name + ":" + desc);
            return;
        }
        String key = name + ":" + desc;
        Integer access = findMemberInHierarchy(start, key, false);
        if (access == null) {
            errors.add(site + ": NoSuchFieldError -> " + owner + "." + name + ":" + desc);
            return;
        }
        boolean actualStatic = (access & Opcodes.ACC_STATIC) != 0;
        if (actualStatic != expectStatic) {
            errors.add(site + ": static mismatch on field " + owner + "." + name);
        }
        if ((access & Opcodes.ACC_PRIVATE) != 0 && !site.startsWith(owner + ".")) {
            errors.add(site + ": IllegalAccessError (private field) -> " + owner + "." + name);
        }
    }

    private void verifyMethodReference(String site, String owner, String name, String desc, boolean expectStatic) {
        if (owner.startsWith("[")) {
            owner = "java/lang/Object";
        }
        ClassMeta start = resolveClass(owner);
        if (start == null) {
            errors.add(site + ": unresolved method owner " + owner + "." + name + desc);
            return;
        }
        String key = name + desc;
        Integer access = findMemberInHierarchy(start, key, true);
        if (access == null) {
            errors.add(site + ": NoSuchMethodError -> " + owner + "." + name + desc);
            return;
        }
        boolean actualStatic = (access & Opcodes.ACC_STATIC) != 0;
        if (actualStatic != expectStatic) {
            errors.add(site + ": static mismatch on method " + owner + "." + name + desc);
        }
        if ((access & Opcodes.ACC_PRIVATE) != 0 && !site.startsWith(owner + ".")) {
            errors.add(site + ": IllegalAccessError (private method) -> " + owner + "." + name + desc);
        }
    }

    private Integer findMemberInHierarchy(ClassMeta start, String key, boolean isMethod) {
        Set<String> visited = new HashSet<>();
        Deque<ClassMeta> queue = new ArrayDeque<>();
        queue.add(start);
        while (!queue.isEmpty()) {
            ClassMeta curr = queue.poll();
            if (curr == null || !visited.add(curr.internalName)) {
                continue;
            }
            Map<String, Integer> map = isMethod ? curr.methods : curr.fields;
            if (map.containsKey(key)) {
                return map.get(key);
            }
            // Constructors are not inherited
            if (isMethod && key.startsWith("<init>")) {
                return null;
            }
            if (curr.superName != null) {
                queue.add(resolveClass(curr.superName));
            }
            for (String iface : curr.interfaces) {
                queue.add(resolveClass(iface));
            }
        }
        return null;
    }

    private void verifyReflectiveTargets() {
        ClassMeta pc = resolveClass("net/minecraft/client/multiplayer/PlayerController");
        if (pc == null) {
            errors.add("Reflective target class missing: PlayerController");
            return;
        }
        if (!pc.methods.containsKey("func_78750_j()V")) {
            errors.add("Reflective target missing: PlayerController.func_78750_j()V (syncCurrentPlayItem)");
        }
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
