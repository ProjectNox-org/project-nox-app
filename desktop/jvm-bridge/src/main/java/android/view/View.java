package android.view;

public class View {
    public static final int VISIBLE = 0;
    public static final int INVISIBLE = 4;
    public static final int GONE = 8;
    private volatile ViewParent parent;
    private volatile int width = 1280;
    private volatile int height = 720;
    private volatile float translationX = 0f;
    private volatile float translationY = 0f;
    private volatile int importantForAccessibility = 0;
    public interface OnClickListener {
        void onClick(View v);
    }
    public interface OnLayoutChangeListener {
        void onLayoutChange(View v, int left, int top, int right, int bottom, int oldLeft, int oldTop, int oldRight, int oldBottom);
    }
    public void setOnClickListener(OnClickListener l) {}
    public void addOnLayoutChangeListener(OnLayoutChangeListener listener) {}
    public void removeOnLayoutChangeListener(OnLayoutChangeListener listener) {}
    public void setLayoutParams(ViewGroup.LayoutParams params) {}
    public void setVisibility(int visibility) {}
    void setParent(ViewParent parent) { this.parent = parent; }
    public ViewParent getParent() { return parent; }
    public void measure(int widthMeasureSpec, int heightMeasureSpec) {}
    public void layout(int l, int t, int r, int b) {
        if (r > l) this.width = r - l;
        if (b > t) this.height = b - t;
    }
    public int getWidth() { return width; }
    public int getHeight() { return height; }
    public void setTranslationX(float tx) { this.translationX = tx; }
    public void setTranslationY(float ty) { this.translationY = ty; }
    public float getTranslationX() { return translationX; }
    public float getTranslationY() { return translationY; }
    public void setImportantForAccessibility(int mode) { this.importantForAccessibility = mode; }
    public int getImportantForAccessibility() { return importantForAccessibility; }
    public void setBackgroundColor(int color) {}
    public void setBackground(Object drawable) {}
    public int getMeasuredWidth() { return width; }
    public int getMeasuredHeight() { return height; }
    public boolean post(Runnable action) {
        if (action == null) return false;
        new android.os.Handler(android.os.Looper.getMainLooper()).post(action);
        return true;
    }
    public boolean postDelayed(Runnable action, long delayMillis) {
        if (action == null) return false;
        new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(action, delayMillis);
        return true;
    }

    public static class MeasureSpec {
        public static final int UNSPECIFIED = 0;
        public static final int EXACTLY = 1 << 30;
        public static final int AT_MOST = 2 << 30;
        private static final int MODE_MASK = 3 << 30;

        public static int makeMeasureSpec(int size, int mode) {
            return (size & ~MODE_MASK) | (mode & MODE_MASK);
        }

        public static int getMode(int measureSpec) {
            return measureSpec & MODE_MASK;
        }

        public static int getSize(int measureSpec) {
            return measureSpec & ~MODE_MASK;
        }
    }
}
