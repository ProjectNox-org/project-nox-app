package android.view;

import java.util.concurrent.CopyOnWriteArrayList;

public class ViewGroup extends View implements ViewParent {
    private final CopyOnWriteArrayList<View> children = new CopyOnWriteArrayList<>();

    public int getChildCount() { return children.size(); }
    public View getChildAt(int index) {
        return (index >= 0 && index < children.size()) ? children.get(index) : null;
    }
    public void addView(View child) {
        if (child == null) return;
        children.addIfAbsent(child);
        child.setParent(this);
    }
    public void addView(View child, LayoutParams params) {
        if (child == null) return;
        child.setLayoutParams(params);
        addView(child);
    }
    public void removeView(View view) {
        if (view == null) return;
        if (children.remove(view) && view.getParent() == this) {
            view.setParent(null);
        }
    }
    public void removeAllViews() {
        for (View v : children) {
            if (v.getParent() == this) v.setParent(null);
        }
        children.clear();
    }
    @Override
    public void setLayoutParams(LayoutParams params) {}

    public static class LayoutParams {
        public static final int MATCH_PARENT = -1;
        public static final int WRAP_CONTENT = -2;
        public int width;
        public int height;
        public LayoutParams(int width, int height) { this.width = width; this.height = height; }
    }

    public static class MarginLayoutParams extends LayoutParams {
        public int leftMargin, topMargin, rightMargin, bottomMargin;
        public MarginLayoutParams(int width, int height) { super(width, height); }
        public void setMargins(int left, int top, int right, int bottom) {
            leftMargin = left; topMargin = top; rightMargin = right; bottomMargin = bottom;
        }
    }
}
