package android.widget;

import android.content.Context;

public class ScrollView extends FrameLayout {
    private boolean fillViewport = false;

    public ScrollView(Context context) {
        super(context);
    }

    public boolean isFillViewport() { return fillViewport; }
    public void setFillViewport(boolean fillViewport) { this.fillViewport = fillViewport; }
    public boolean fullScroll(int direction) { return true; }
    public void smoothScrollTo(int x, int y) {}
    public void scrollTo(int x, int y) {}
}
