// Developer probe activity: game files and log live in the app's external
// files directory (Android/data/dev.porthub.kdprobe/files). No game files are
// bundled in the APK.
#include <android/native_activity.h>
#include <android/native_window_jni.h>
#include <pthread.h>
#include <unistd.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <limits.h>
#include "wsi.h"

void display_window(int width, int height);
int kd_probe(int argc, char **argv);
void kd_attach_input(ANativeActivity *app, AInputQueue *queue);
void kd_detach_input(ANativeActivity *app, AInputQueue *queue);
void kd_input_focus(ANativeActivity *app, int focused);
void render_pause(int pause);
static void paused_cb(ANativeActivity *app) { (void)app; render_pause(1); }
static void resumed_cb(ANativeActivity *app) { (void)app; render_pause(0); }
static ANativeWindow *window_ref;
static void *worker(void *arg)
{
    (void)arg;
    char *args[] = {"kdprobe", NULL};
    int status = kd_probe(1, args);
    fprintf(stderr, "[kd] probe status %d\n", status);
    fflush(NULL);
    return NULL;
}

static void created(ANativeActivity *app, ANativeWindow *window)
{
    (void)app;
    window_ref = window;
    display_window(ANativeWindow_getWidth(window), ANativeWindow_getHeight(window));
    hades_set_window(window);
    fprintf(stderr, "[kd] window %dx%d\n", ANativeWindow_getWidth(window), ANativeWindow_getHeight(window));
    fflush(NULL);
    static int started;
    if (started) return;
    started = 1;
    pthread_t thread;
    pthread_attr_t attr;
    pthread_attr_init(&attr);
    pthread_attr_setstacksize(&attr, 8 << 20);
    int error = pthread_create(&thread, &attr, worker, NULL);
    pthread_attr_destroy(&attr);
    if (error) ANativeActivity_finish(app);
    else pthread_detach(thread);
}

static void destroyed(ANativeActivity *app, ANativeWindow *window)
{
    (void)app; (void)window;
    hades_set_window(NULL);
}

void ANativeActivity_onCreate(ANativeActivity *app, void *state, size_t size)
{
    (void)state; (void)size;
    char base[PATH_MAX], logpath[PATH_MAX], game[PATH_MAX];
    const char *ext = app->externalDataPath ? app->externalDataPath : app->internalDataPath;
    snprintf(base, sizeof base, "%s", ext ? ext : ".");
    const char *log_env = getenv("KD_LOG_FILE");
    if (log_env && *log_env) snprintf(logpath, sizeof logpath, "%s", log_env);
    else snprintf(logpath, sizeof logpath, "%s/kdprobe.log", base);
    if (!freopen(logpath, "w", stderr)) {
        ANativeActivity_finish(app);
        return;
    }
    setvbuf(stderr, NULL, _IONBF, 0);
    const char *game_env = getenv("KD_GAME_DIR");
    if (game_env && *game_env) snprintf(game, sizeof game, "%s", game_env);
    else snprintf(game, sizeof game, "%s/game", base);
    char stub[PATH_MAX], dxvk[PATH_MAX];
    snprintf(stub, sizeof stub, "%s/stub-x64", app->internalDataPath ? app->internalDataPath : base);
    snprintf(dxvk, sizeof dxvk, "%s/dxvk", app->internalDataPath ? app->internalDataPath : base);
    setenv("KD_STUB", stub, 1);
    setenv("KD_DXVK_DIR", dxvk, 1);
    if (chdir(game)) {
        fprintf(stderr, "[kd] cannot chdir %s\n", game);
        ANativeActivity_finish(app);
        return;
    }
    fprintf(stderr, "[kd] start cwd=%s log=%s\n", game, logpath);
    app->callbacks->onInputQueueCreated = kd_attach_input;
    app->callbacks->onInputQueueDestroyed = kd_detach_input;
    app->callbacks->onWindowFocusChanged = kd_input_focus;
    app->callbacks->onPause = paused_cb;
    app->callbacks->onResume = resumed_cb;
    app->callbacks->onNativeWindowCreated = created;
    app->callbacks->onNativeWindowDestroyed = destroyed;
}
