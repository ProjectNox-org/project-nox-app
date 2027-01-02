package android.graphics.drawable;

/** Minimal Android GradientDrawable shim for headless extension preference/dialog screens. */
public class GradientDrawable extends Drawable {
    public static final int RECTANGLE = 0;
    public static final int OVAL = 1;
    public static final int LINE = 2;
    public static final int RING = 3;

    public enum Orientation {
        TOP_BOTTOM,
        TR_BL,
        RIGHT_LEFT,
        BR_TL,
        BOTTOM_TOP,
        BL_TR,
        LEFT_RIGHT,
        TL_BR
    }

    private int shape = RECTANGLE;
    private int color = 0;
    private int[] colors;
    private Orientation orientation = Orientation.TOP_BOTTOM;
    private float cornerRadius = 0f;
    private float[] cornerRadii;
    private int strokeWidth = 0;
    private int strokeColor = 0;

    public GradientDrawable() {}

    public GradientDrawable(Orientation orientation, int[] colors) {
        this.orientation = orientation != null ? orientation : Orientation.TOP_BOTTOM;
        this.colors = colors;
    }

    public int getShape() { return shape; }
    public void setShape(int shape) { this.shape = shape; }
    public int getColor() { return color; }
    public void setColor(int argb) { this.color = argb; }
    public int[] getColors() { return colors; }
    public void setColors(int[] colors) { this.colors = colors; }
    public Orientation getOrientation() { return orientation; }
    public void setOrientation(Orientation orientation) { this.orientation = orientation != null ? orientation : Orientation.TOP_BOTTOM; }
    public float getCornerRadius() { return cornerRadius; }
    public void setCornerRadius(float radius) { this.cornerRadius = radius; }
    public float[] getCornerRadii() { return cornerRadii; }
    public void setCornerRadii(float[] radii) { this.cornerRadii = radii; }
    public void setStroke(int width, int color) {
        this.strokeWidth = width;
        this.strokeColor = color;
    }
    public void setStroke(int width, int color, float dashWidth, float dashGap) {
        this.strokeWidth = width;
        this.strokeColor = color;
    }
    public int getStrokeWidth() { return strokeWidth; }
    public int getStrokeColor() { return strokeColor; }
    public void setSize(int width, int height) {}
    public Drawable mutate() { return this; }
}
