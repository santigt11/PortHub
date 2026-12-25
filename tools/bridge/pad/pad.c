/*
 * Lets VirtualPad.java add the touch controls to this process's own list of input devices. Android 9 and later refuse
 * reflection into the two classes that hold it. The runtime's own switch for that is called from a thread with no Java
 * code on it, which it answers; only those two classes are opened, and only in this process.
 */
#include <jni.h>
#include <pthread.h>

static void *open_up(void *vm_) {
    JavaVM *vm = vm_;
    JNIEnv *e;
    if ((*vm)->AttachCurrentThread(vm, &e, NULL) != JNI_OK) return NULL;
    jclass c = (*e)->FindClass(e, "dalvik/system/VMRuntime");
    jmethodID get = c ? (*e)->GetStaticMethodID(e, c, "getRuntime", "()Ldalvik/system/VMRuntime;") : NULL;
    jmethodID set = get ? (*e)->GetMethodID(e, c, "setHiddenApiExemptions", "([Ljava/lang/String;)V") : NULL;
    if (set) {
        const char *names[] = { "Landroid/hardware/input/InputManager", "Landroid/hardware/input/InputManagerGlobal",
            "Landroid/hardware/input/InputDeviceIdentifier", "Landroid/view/InputDevice" };
        jobject runtime = (*e)->CallStaticObjectMethod(e, c, get);
        jobjectArray a = (*e)->NewObjectArray(e, 4, (*e)->FindClass(e, "java/lang/String"), NULL);
        for (int i = 0; i < 4; i++) (*e)->SetObjectArrayElement(e, a, i, (*e)->NewStringUTF(e, names[i]));
        (*e)->CallVoidMethod(e, runtime, set, a);
    }
    if ((*e)->ExceptionCheck(e)) (*e)->ExceptionClear(e);   /* VirtualPad.java then finds out and says so */
    (*vm)->DetachCurrentThread(vm);
    return NULL;
}

JNIEXPORT jint JNI_OnLoad(JavaVM *vm, void *reserved) {
    (void)reserved;
    pthread_t t;
    if (!pthread_create(&t, NULL, open_up, vm)) pthread_join(t, NULL);
    return JNI_VERSION_1_6;
}
