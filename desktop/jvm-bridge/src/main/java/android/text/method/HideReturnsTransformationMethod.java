package android.text.method;

/** Minimal Android HideReturnsTransformationMethod shim. */
public class HideReturnsTransformationMethod implements TransformationMethod {
    private static final HideReturnsTransformationMethod INSTANCE = new HideReturnsTransformationMethod();
    public static HideReturnsTransformationMethod getInstance() { return INSTANCE; }
    @Override
    public CharSequence getTransformation(CharSequence source, android.view.View view) {
        return source;
    }
}
