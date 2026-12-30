package com.qsh.fov;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Field;
import java.lang.reflect.Method;

// 精简版 HiddenApiBypass 核心（LSPosed Apache-2.0 思路）：
// 用 Unsafe 直接读 ART 的 Class.methods / Executable.artMethod，
// 把隐藏方法塞进一个本地 stub Method 再 invoke，绕过 Android 16 的 blocked 隐藏 API 限制。
public final class HiddenApiLite {
    public static String lastError = "";

    private static Object unsafeObj;
    private static Method mOffset, mGetLong, mPutLong, mGetInt;
    private static long methodOffset, artOffset, methodsOffset;
    private static long artMethodSize, artMethodBias;
    private static boolean ready;

    public static boolean isReady() { return ready; }

    // 以下 mimic 类的字段/顺序必须与 ART 运行时的真实结构一致（照搬 HiddenApiBypass Helper）
    static class MimicAccessibleObject { private boolean override; }
    static class MimicExecutable extends MimicAccessibleObject {
        private Class declaringClass;
        private Class declaringClassOfOverriddenMethod;
        private Object[] parameters;
        private long artMethod;
        private int accessFlags;
    }
    static class MimicField extends MimicAccessibleObject {
        private int accessFlags;
        private Class declaringClass;
        private int artFieldIndex;
        private int offset;
        private Class type;
    }
    @SuppressWarnings("unused")
    static final class MimicClass {
        private transient ClassLoader classLoader;
        private transient Class<?> componentType;
        private transient Object dexCache;
        private transient Object extData;
        private transient Object[] ifTable;
        private transient String name;
        private transient Class<?> superClass;
        private transient Object vtable;
        private transient long iFields;
        private transient long methods;
        private transient long sFields;
        private transient int accessFlags;
        private transient int classFlags;
        private transient int classSize;
        private transient int clinitThreadId;
        private transient int dexClassDefIndex;
        private transient volatile int dexTypeIndex;
        private transient int numReferenceInstanceFields;
        private transient int numReferenceStaticFields;
        private transient int objectSize;
        private transient int objectSizeAllocFastPath;
        private transient int primitiveType;
        private transient int referenceInstanceOffsets;
        private transient int status;
        private transient short copiedMethodsOffset;
        private transient short virtualMethodsOffset;
    }
    static class MimicMethodHandle {
        private final MethodType type = null;
        private MethodType nominalType;
        private MethodHandle cachedSpreadInvoker;
        protected final int handleKind = 0;
        protected final long artFieldOrMethod = 0;
    }
    public static class NeverCall {
        private static void a() {}
        private static void b() {}
        private static int s;
        private static int t;
        private int i;
        private int j;
    }
    public static class InvokeStub {
        private static Object invoke(Object... args) { throw new IllegalStateException("Failed to invoke the method"); }
        private InvokeStub(Object... args) { throw new IllegalStateException("Failed to new an instance"); }
    }

    static {
        try {
            Class<?> uc = Class.forName("sun.misc.Unsafe");
            Object u = null;
            try {
                Method gum = uc.getMethod("getUnsafe");
                gum.setAccessible(true);
                u = gum.invoke(null);
            } catch (Throwable ignored) {}
            if (u == null) {
                Field uf = uc.getDeclaredField("theUnsafe");
                uf.setAccessible(true);
                u = uf.get(null);
            }
            if (u == null) throw new IllegalStateException("no Unsafe instance");
            unsafeObj = u;
            mOffset = uc.getMethod("objectFieldOffset", Field.class);
            mGetLong = uc.getMethod("getLong", Object.class, long.class);
            mPutLong = uc.getMethod("putLong", Object.class, long.class, long.class);
            mGetInt = uc.getMethod("getInt", Object.class, long.class);
            methodOffset = offset(MimicExecutable.class.getDeclaredField("artMethod"));
            artOffset = offset(MimicMethodHandle.class.getDeclaredField("artFieldOrMethod"));
            methodsOffset = offset(MimicClass.class.getDeclaredField("methods"));

            Method a = NeverCall.class.getDeclaredMethod("a");
            Method b = NeverCall.class.getDeclaredMethod("b");
            a.setAccessible(true);
            b.setAccessible(true);
            MethodHandle ha = MethodHandles.lookup().unreflect(a);
            MethodHandle hb = MethodHandles.lookup().unreflect(b);
            long aAddr = getLong(ha, artOffset);
            long bAddr = getLong(hb, artOffset);
            long methods = getLong(NeverCall.class, methodsOffset);
            artMethodSize = bAddr - aAddr;
            artMethodBias = aAddr - methods - artMethodSize;
            ready = artMethodSize > 0;
            if (!ready) lastError = "bad artMethodSize " + artMethodSize;
        } catch (Throwable t) {
            lastError = "init: " + t;
            ready = false;
        }
    }

    private HiddenApiLite() {}

    private static long offset(Field f) throws Exception {
        return ((Long) mOffset.invoke(unsafeObj, f)).longValue();
    }
    private static long getLong(Object o, long off) throws Exception {
        return ((Long) mGetLong.invoke(unsafeObj, o, off)).longValue();
    }
    private static void putLong(Object o, long off, long v) throws Exception {
        mPutLong.invoke(unsafeObj, o, off, v);
    }
    private static int getInt(long addr) throws Exception {
        return ((Integer) mGetInt.invoke(unsafeObj, null, addr)).intValue();
    }

    // 调 clazz 上声明的隐藏方法（按方法名 + 参数匹配，会遍历 ART 的真实方法表）
    public static Object invoke(Class<?> clazz, Object thiz, String methodName, Object... args) throws Throwable {
        if (!ready) throw new NoSuchMethodException("HiddenApiLite not ready: " + lastError);
        Method stub = InvokeStub.class.getDeclaredMethod("invoke", Object[].class);
        stub.setAccessible(true);
        long methods = getLong(clazz, methodsOffset);
        if (methods == 0) throw new NoSuchMethodException(methodName);
        int num = getInt(methods);
        for (int i = 0; i < num; i++) {
            long artMethod = methods + i * artMethodSize + artMethodBias;
            putLong(stub, methodOffset, artMethod);
            String name;
            try { name = stub.getName(); } catch (Throwable t) { continue; }
            if (!methodName.equals(name)) continue;
            Class<?>[] params;
            try { params = stub.getParameterTypes(); } catch (Throwable t) { continue; }
            if (!match(params, args)) continue;
            try {
                return stub.invoke(thiz, args);
            } catch (java.lang.reflect.InvocationTargetException e) {
                throw e.getCause();
            }
        }
        throw new NoSuchMethodException("not found: " + clazz.getName() + "." + methodName);
    }

    private static boolean match(Class<?>[] params, Object[] args) {
        if (params.length != args.length) return false;
        for (int i = 0; i < params.length; i++) {
            Class<?> p = params[i];
            Object a = args[i];
            if (p.isPrimitive()) {
                if (p == int.class && !(a instanceof Integer)) return false;
                if (p == long.class && !(a instanceof Long)) return false;
                if (p == boolean.class && !(a instanceof Boolean)) return false;
                if (p == float.class && !(a instanceof Float)) return false;
                if (p == double.class && !(a instanceof Double)) return false;
                if (p == short.class && !(a instanceof Short)) return false;
                if (p == byte.class && !(a instanceof Byte)) return false;
                if (p == char.class && !(a instanceof Character)) return false;
            } else if (a != null && !p.isInstance(a)) return false;
        }
        return true;
    }
}
