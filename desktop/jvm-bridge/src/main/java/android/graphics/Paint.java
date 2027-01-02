package android.graphics;

public class Paint {
    public enum Align {
        LEFT,
        CENTER,
        RIGHT
    }

    public static class FontMetrics {
        public float top;
        public float ascent;
        public float descent;
        public float bottom;
        public float leading;
    }

    private float textSize = 14f;
    private int color = Color.BLACK;
    private Typeface typeface = Typeface.DEFAULT;
    private boolean antiAlias = true;
    private ColorFilter colorFilter;
    private Align align = Align.LEFT;
    private Shader shader;

    public Paint() {}
    public Paint(int flags) {}
    public Paint(Paint paint) {
        if (paint != null) {
            this.textSize = paint.textSize;
            this.color = paint.color;
            this.typeface = paint.typeface;
            this.antiAlias = paint.antiAlias;
            this.colorFilter = paint.colorFilter;
        }
    }

    public float measureText(String text) {
        if (text == null || text.isEmpty()) return 0f;
        return text.length() * (textSize * 0.56f);
    }

    public float getTextSize() { return textSize; }
    public void setTextSize(float textSize) { if (textSize > 0f) this.textSize = textSize; }
    public int getColor() { return color; }
    public void setColor(int color) { this.color = color; }
    public Typeface getTypeface() { return typeface; }
    public Typeface setTypeface(Typeface typeface) {
        this.typeface = typeface != null ? typeface : Typeface.DEFAULT;
        return this.typeface;
    }
    public boolean isAntiAlias() { return antiAlias; }
    public void setAntiAlias(boolean aa) { this.antiAlias = aa; }
    public ColorFilter getColorFilter() { return colorFilter; }
    public ColorFilter setColorFilter(ColorFilter filter) {
        this.colorFilter = filter;
        return filter;
    }
    public Align getTextAlign() { return align; }
    public void setTextAlign(Align align) { this.align = align != null ? align : Align.LEFT; }
    public Shader getShader() { return shader; }
    public Shader setShader(Shader shader) {
        this.shader = shader;
        return shader;
    }
    public FontMetrics getFontMetrics() {
        FontMetrics fm = new FontMetrics();
        fm.ascent = -textSize * 0.8f;
        fm.top = -textSize;
        fm.descent = textSize * 0.2f;
        fm.bottom = textSize * 0.25f;
        return fm;
    }
    public boolean hasGlyph(String string) {
        if (string == null || string.isEmpty()) return false;
        return true;
    }
}
