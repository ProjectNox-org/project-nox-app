package android.view;

/** Minimal Android WindowManager stub for desktop interactive Dialog/WebView promotion. */
public interface WindowManager {
    class LayoutParams extends ViewGroup.LayoutParams {
        public static final int FLAG_DIM_BEHIND = 0x00000002;
        public static final int FLAG_NOT_FOCUSABLE = 0x00000008;
        public static final int FLAG_NOT_TOUCHABLE = 0x00000010;
        public static final int MATCH_PARENT = -1;
        public static final int WRAP_CONTENT = -2;

        public float alpha = 1.0f;
        public int flags = 0;
        public float dimAmount = 0.0f;
        public int type = 0;
        public int format = 0;
        public int gravity = 0;
        public int x = 0;
        public int y = 0;

        public LayoutParams() {
            super(MATCH_PARENT, MATCH_PARENT);
        }

        public LayoutParams(int width, int height) {
            super(width, height);
        }
    }
}
