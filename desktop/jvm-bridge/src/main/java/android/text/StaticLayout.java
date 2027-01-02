package android.text;

import android.graphics.Canvas;
import java.util.ArrayList;
import java.util.List;

public class StaticLayout extends Layout {
    private final String text;
    private final TextPaint paint;
    private final int width;
    private final Alignment alignment;
    private final float spacingMult;
    private final float spacingAdd;
    private final List<String> lines;
    private final int lineHeight;
    private final int height;

    public StaticLayout(
        CharSequence source,
        TextPaint paint,
        int width,
        Alignment align,
        float spacingmult,
        float spacingadd,
        boolean includepad
    ) {
        this.text = source == null ? "" : source.toString();
        this.paint = paint != null ? paint : new TextPaint();
        this.width = Math.max(1, width);
        this.alignment = align != null ? align : Alignment.ALIGN_NORMAL;
        this.spacingMult = spacingmult <= 0f ? 1f : spacingmult;
        this.spacingAdd = spacingadd;
        float textSize = this.paint.getTextSize() > 0f ? this.paint.getTextSize() : 14f;
        this.lineHeight = Math.max(12, Math.round(textSize * 1.3f * this.spacingMult + this.spacingAdd));
        this.lines = wrapLines(this.text, this.paint, this.width);
        this.height = Math.max(32, this.lines.size() * this.lineHeight + 16);
    }

    private static List<String> wrapLines(String raw, TextPaint paint, int maxWidth) {
        List<String> out = new ArrayList<>();
        String[] paragraphs = raw.split("\\r?\\n", -1);
        for (String para : paragraphs) {
            if (para.isEmpty()) {
                out.add("");
                continue;
            }
            String[] words = para.split("\\s+");
            StringBuilder cur = new StringBuilder();
            for (String w : words) {
                if (w.isEmpty()) continue;
                String candidate = cur.length() == 0 ? w : (cur + " " + w);
                if (cur.length() > 0 && paint.measureText(candidate) > maxWidth) {
                    out.add(cur.toString());
                    cur.setLength(0);
                    cur.append(w);
                } else {
                    cur.setLength(0);
                    cur.append(candidate);
                }
            }
            if (cur.length() > 0) out.add(cur.toString());
        }
        if (out.isEmpty()) out.add("");
        return out;
    }

    @Override public int getWidth() { return width; }
    @Override public int getHeight() { return height; }
    @Override public int getLineCount() { return lines.size(); }

    public static final class Builder {
        private final CharSequence source;
        private final int start;
        private final int end;
        private final TextPaint paint;
        private final int width;
        private Alignment alignment = Alignment.ALIGN_NORMAL;
        private float spacingAdd = 0f;
        private float spacingMult = 1f;
        private boolean includePad = true;

        private Builder(CharSequence source, int start, int end, TextPaint paint, int width) {
            this.source = source == null ? "" : source;
            this.start = Math.max(0, start);
            this.end = Math.min(this.source.length(), Math.max(this.start, end));
            this.paint = paint != null ? paint : new TextPaint();
            this.width = Math.max(1, width);
        }

        public static Builder obtain(CharSequence source, int start, int end, TextPaint paint, int width) {
            return new Builder(source, start, end, paint, width);
        }

        public Builder setAlignment(Alignment alignment) {
            if (alignment != null) this.alignment = alignment;
            return this;
        }

        public Builder setLineSpacing(float spacingAdd, float spacingMult) {
            this.spacingAdd = spacingAdd;
            this.spacingMult = spacingMult;
            return this;
        }

        public Builder setIncludePad(boolean includePad) {
            this.includePad = includePad;
            return this;
        }

        public Builder setBreakStrategy(int breakStrategy) {
            return this;
        }

        public Builder setHyphenationFrequency(int hyphenationFrequency) {
            return this;
        }

        public Builder setJustificationMode(int justificationMode) {
            return this;
        }

        public Builder setMaxLines(int maxLines) {
            return this;
        }

        public Builder setEllipsizedWidth(int ellipsizedWidth) {
            return this;
        }

        public Builder setIndents(int[] leftIndents, int[] rightIndents) {
            return this;
        }

        public Builder setUseLineSpacingFromFallbacks(boolean useLineSpacingFromFallbacks) {
            return this;
        }

        public Builder setFallbackLineSpacing(boolean enabled) {
            return this;
        }

        public StaticLayout build() {
            return new StaticLayout(
                source.subSequence(start, end),
                paint,
                width,
                alignment,
                spacingMult,
                spacingAdd,
                includePad
            );
        }
    }

    @Override
    public void draw(Canvas canvas) {
        if (canvas == null) return;
        float textSize = paint.getTextSize() > 0f ? paint.getTextSize() : 14f;
        float y = 8f + textSize;
        for (String line : lines) {
            float x = 0f;
            if (alignment == Alignment.ALIGN_CENTER) {
                x = Math.max(0f, (width - paint.measureText(line)) / 2f);
            } else if (alignment == Alignment.ALIGN_OPPOSITE) {
                x = Math.max(0f, width - paint.measureText(line));
            }
            canvas.drawText(line, x, y, paint);
            y += lineHeight;
        }
    }
}
