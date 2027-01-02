package android.app;

import android.content.ContextWrapper;
import android.os.Bundle;
import java.io.File;
import java.util.concurrent.CopyOnWriteArrayList;

public class Application extends ContextWrapper {
    private final CopyOnWriteArrayList<ActivityLifecycleCallbacks> lifecycleCallbacks =
        new CopyOnWriteArrayList<>();
    private final Activity foregroundActivity;

    public Application(File baseDir) {
        super(baseDir);
        this.foregroundActivity = new Activity(this);
    }

    public Application() {
        super(new File(System.getProperty("java.io.tmpdir"), "nox-ext-sandbox"));
        this.foregroundActivity = new Activity(this);
    }

    public Activity getForegroundActivity() {
        return foregroundActivity;
    }

    public void registerActivityLifecycleCallbacks(ActivityLifecycleCallbacks callback) {
        if (callback == null) return;
        lifecycleCallbacks.addIfAbsent(callback);
        // Immediately report the active desktop host Activity so extensions tracking
        // foreground state via Application.registerActivityLifecycleCallbacks (e.g.
        // KeiyoushiWebView Turnstile dialogs) can promote the desktop WebView window.
        try {
            callback.onActivityResumed(foregroundActivity);
        } catch (Throwable ignored) {}
    }

    public void unregisterActivityLifecycleCallbacks(ActivityLifecycleCallbacks callback) {
        if (callback == null) return;
        lifecycleCallbacks.remove(callback);
    }

    public int getLifecycleCallbackCount() {
        return lifecycleCallbacks.size();
    }

    public interface ActivityLifecycleCallbacks {
        void onActivityCreated(Activity activity, Bundle savedInstanceState);
        void onActivityStarted(Activity activity);
        void onActivityResumed(Activity activity);
        void onActivityPaused(Activity activity);
        void onActivityStopped(Activity activity);
        void onActivitySaveInstanceState(Activity activity, Bundle outState);
        void onActivityDestroyed(Activity activity);
    }
}
