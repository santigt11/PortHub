package bitter.jnibridge;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;

public class JNIBridge {
    public static native Object invoke(long ptr, Class<?> declaringClass, Method method, Object[] args);
    public static native void delete(long ptr);

    public static Object newInterfaceProxy(long ptr, Class<?>[] interfaces) {
        return Proxy.newProxyInstance(JNIBridge.class.getClassLoader(), interfaces, new a(ptr));
    }

    public static void disableInterfaceProxy(Object proxy) {
        ((a) Proxy.getInvocationHandler(proxy)).a();
    }

    static final class a implements InvocationHandler {
        private Object a = new Object[0];
        private long b;

        public a(long ptr) { b = ptr; }

        public final void a() {
            synchronized (a) { b = 0; }
        }

        @SuppressWarnings("deprecation")
        public final void finalize() {
            synchronized (a) {
                long p = b;
                if (p == 0) return;
                delete(p);
            }
        }

        public final Object invoke(Object proxy, Method method, Object[] args) {
            synchronized (a) {
                long p = b;
                if (p == 0) return null;
                try {
                    return JNIBridge.invoke(p, method.getDeclaringClass(), method, args);
                } catch (NoSuchMethodError e) {
                    // New default interface methods (e.g. ServiceConnection.onServiceConnected with three
                    // arguments in Android 17) are unknown to the 2017 Unity bridge; ignore the callback.
                    return null;
                }
            }
        }
    }
}
