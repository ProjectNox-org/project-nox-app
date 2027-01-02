package android.app;

import android.content.ContextWrapper;
import android.content.Intent;
import android.os.Bundle;
import java.io.File;

public class Activity extends ContextWrapper {
    private final Application application;

    public Activity() {
        super(new File(System.getProperty("java.io.tmpdir"), "nox-ext-sandbox"));
        this.application = null;
    }

    public Activity(Application app) {
        super(app != null ? app : new Application());
        this.application = app;
    }

    public Application getApplication() {
        return application;
    }

    public boolean isFinishing() {
        return false;
    }

    public boolean isDestroyed() {
        return false;
    }

    protected void onCreate(Bundle savedInstanceState) {}
    public Intent getIntent() { return new Intent(); }
    public void finish() {}
}
