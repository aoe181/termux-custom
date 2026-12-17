package com.termux.view;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.os.Build;

import com.termux.terminal.TerminalBuffer;
import com.termux.terminal.TerminalEmulator;
import com.termux.terminal.TerminalRow;
import com.termux.terminal.TextStyle;
import com.termux.terminal.WcWidth;

/**
 * Renderer of a {@link TerminalEmulator} into a {@link Canvas}.
 * <p/>
 * Saves font metrics, so needs to be recreated each time the typeface or font size changes.
 */
public final class TerminalRenderer {

    final int mTextSize;
    final Typeface mTypeface;
    private final Paint mTextPaint = new Paint();

    /** Last values applied to mTextPaint, so per-run Paint setters can skip no-op calls. */
    private int mLastPaintColor;
    private boolean mLastFakeBoldText;
    private boolean mLastUnderlineText;
    private float mLastTextSkewX;
    private boolean mLastStrikeThruText;

    /** The width of a single mono spaced character obtained by {@link Paint#measureText(String)} on a single 'X'. */
    final float mFontWidth;
    /** The {@link Paint#getFontSpacing()}. See http://www.fampennings.nl/maarten/android/08numgrid/font.png */
    final int mFontLineSpacing;
    /** The {@link Paint#ascent()}. See http://www.fampennings.nl/maarten/android/08numgrid/font.png */
    private final int mFontAscent;
    /** The {@link #mFontLineSpacing} + {@link #mFontAscent}. */
    final int mFontLineSpacingAndAscent;

    private final float[] asciiMeasures = new float[127];

    /** Measured widths of non-ASCII code points, keyed by code point and stored as
     *  {@link Float#floatToRawIntBits}. Without this, every CJK character calls
     *  {@link Paint#measureText} on every frame (a JNI round trip per code point),
     *  because {@link #asciiMeasures} only covers 0-126. Safe to key by code point alone:
     *  this is a monospaced grid, so a glyph's advance does not depend on its neighbours.
     *  The renderer is recreated whenever the typeface or text size changes
     *  ({@code TerminalView.setTypeface}/{@code setTextSize}), so the cache can never
     *  outlive the metrics it was measured with. */
    private final android.util.SparseIntArray mCodePointWidthCache = new android.util.SparseIntArray();

    // Sixel 位图连续 run 合并(减少 drawBitmap 数量和 Rect/RectF 分配):
    // 一张位图跨行画,逐 cell 画 = O(cell) drawBitmap,合并连续 cell = O(行) drawBitmap。
    // 跨终端行、遇非位图 cell 或位图消失时 flush。
    private Bitmap bmpRunBitmap;
    private int bmpRunX0, bmpRunY0, bmpRunLen, bmpRunStartCol;
    private float bmpRunTop, bmpRunCellW, bmpRunCellH;
    /** Reused draw rects: flush runs once per row segment per frame. */
    private final Rect bmpRunSrcRect = new Rect();
    private final RectF bmpRunDestRect = new RectF();
    private final Rect bmpRunCellRect = new Rect();

    public TerminalRenderer(int textSize, Typeface typeface) {
        mTextSize = textSize;
        mTypeface = typeface;

        mTextPaint.setTypeface(typeface);
        mTextPaint.setAntiAlias(true);
        mTextPaint.setTextSize(textSize);
        mLastPaintColor = mTextPaint.getColor();
        mLastFakeBoldText = mTextPaint.isFakeBoldText();
        mLastUnderlineText = mTextPaint.isUnderlineText();
        mLastTextSkewX = mTextPaint.getTextSkewX();
        mLastStrikeThruText = mTextPaint.isStrikeThruText();

        mFontLineSpacing = (int) Math.ceil(mTextPaint.getFontSpacing());
        mFontAscent = (int) Math.ceil(mTextPaint.ascent());
        mFontLineSpacingAndAscent = mFontLineSpacing + mFontAscent;
        mFontWidth = mTextPaint.measureText("X");

        StringBuilder sb = new StringBuilder(" ");
        for (int i = 0; i < asciiMeasures.length; i++) {
            sb.setCharAt(0, (char) i);
            asciiMeasures[i] = mTextPaint.measureText(sb, 0, 1);
        }
    }

    /** Render the terminal to a canvas with at a specified row scroll, and an optional rectangular selection. */
    public final void render(TerminalEmulator mEmulator, Canvas canvas, int topRow,
                             int selectionY1, int selectionY2, int selectionX1, int selectionX2) {
        final boolean reverseVideo = mEmulator.isReverseVideo();
        final int endRow = topRow + mEmulator.mRows;
        final int columns = mEmulator.mColumns;
        final int cursorCol = mEmulator.getCursorCol();
        final int cursorRow = mEmulator.getCursorRow();
        final boolean cursorVisible = mEmulator.shouldCursorBeVisible();
        final TerminalBuffer screen = mEmulator.getScreen();
        final int[] palette = mEmulator.mColors.mCurrentColors;
        final int cursorShape = mEmulator.getCursorStyle();

        if (reverseVideo)
            canvas.drawColor(palette[TextStyle.COLOR_INDEX_FOREGROUND], PorterDuff.Mode.SRC);

        float heightOffset = mFontLineSpacingAndAscent;
        for (int row = topRow; row < endRow; row++) {
            heightOffset += mFontLineSpacing;

            // 上一行未 flush 的位图 run 结束
            flushSixelRun(canvas);

            final int cursorX = (row == cursorRow && cursorVisible) ? cursorCol : -1;
            int selx1 = -1, selx2 = -1;
            if (row >= selectionY1 && row <= selectionY2) {
                if (row == selectionY1) selx1 = selectionX1;
                selx2 = (row == selectionY2) ? selectionX2 : mEmulator.mColumns;
            }

            TerminalRow lineObject = screen.allocateFullLineIfNecessary(screen.externalToInternalRow(row));
            final char[] line = lineObject.mText;
            final int charsUsedInLine = lineObject.getSpaceUsed();

            // Skip rows that are provably nothing but default-styled spaces. The loop below
            // would otherwise scan every column of them and end with a single drawTextRun
            // painting invisible spaces: on a mostly empty screen that is most of the rows.
            // Three cases are excluded because they need this row painted even when the text
            // is all spaces: the cursor row (drawn by the run loop), a selected row (the
            // selection background), and reverse video (the whole row inverts). Everything
            // else is left to isBlankForColumns(), which only returns true when both the
            // characters and the styles are the plain default.
            if (cursorX == -1 && selx1 == -1 && selx2 == -1 && !reverseVideo
                && lineObject.isBlankForColumns(columns)) {
                continue;
            }

            long lastRunStyle = 0;
            boolean lastRunInsideCursor = false;
            boolean lastRunInsideSelection = false;
            int lastRunStartColumn = -1;
            int lastRunStartIndex = 0;
            boolean lastRunFontWidthMismatch = false;
            int currentCharIndex = 0;
            float measuredWidthForRun = 0.f;
            // All chars are single-width non-surrogates: skip per-char width/surrogate checks.
            final boolean simpleRow = lineObject.hasOnlyOneWidthChars();

            for (int column = 0; column < columns; ) {
                final char charAtIndex = line[currentCharIndex];
                final boolean charIsHighsurrogate = !simpleRow && Character.isHighSurrogate(charAtIndex);
                final int charsForCodePoint = charIsHighsurrogate ? 2 : 1;
                final int codePoint = charIsHighsurrogate ? Character.toCodePoint(charAtIndex, line[currentCharIndex + 1]) : charAtIndex;
                final long style = lineObject.getStyle(column);
                if (TextStyle.isTerminalBitmap(style)) {
                    Bitmap bitmap = mEmulator.getScreen().getSixelBitmap(style);
                    if (bitmap != null) {
                        int bx = TextStyle.getTerminalBitmapX(style);
                        int by = TextStyle.getTerminalBitmapY(style);
                        // 连续同位图且与前一 cell 相邻、不跨行时跨进 run;否则 flush 旧 run 重开。
                        if (bmpRunLen == 0 || bmpRunBitmap != bitmap
                                || bmpRunX0 + bmpRunLen != bx || bmpRunY0 != by) {
                            flushSixelRun(canvas);
                            bmpRunBitmap = bitmap;
                            bmpRunX0 = bx; bmpRunY0 = by;
                            bmpRunLen = 1;
                            bmpRunStartCol = column;
                            bmpRunTop = heightOffset - mFontLineSpacing;
                            if (!mEmulator.getScreen().getSixelRect(style, bmpRunCellRect)) {
                                // Bitmap collected between the two lookups (GC runs on the
                                // emulator thread): drop the run, this cell stays empty.
                                bmpRunBitmap = null;
                                bmpRunLen = 0;
                            } else {
                                bmpRunCellW = bmpRunCellRect.width();
                                bmpRunCellH = bmpRunCellRect.height();
                            }
                        } else {
                            bmpRunLen++;
                        }
                        column += 1;
                        measuredWidthForRun = 0.f;
                        lastRunStyle = 0;
                        lastRunInsideCursor = false;
                        lastRunStartColumn = column + 1;
                        lastRunStartIndex = currentCharIndex;
                        lastRunFontWidthMismatch = false;
                        currentCharIndex += charsForCodePoint;
                        continue;
                    }
                    // 位图数据丢了(GC/清屏):run 中断,flush 之前连续的 run,此 cell 按空 cell 处理。
                    flushSixelRun(canvas);
                    column += 1;
                    measuredWidthForRun = 0.f;
                    lastRunStyle = 0;
                    lastRunInsideCursor = false;
                    lastRunStartColumn = column + 1;
                    lastRunStartIndex = currentCharIndex;
                    lastRunFontWidthMismatch = false;
                    currentCharIndex += charsForCodePoint;
                    continue;
                }
                // 非位图 cell:位图 run 结束
                flushSixelRun(canvas);
                final int codePointWcWidth = simpleRow ? 1 : WcWidth.width(codePoint);
                final boolean insideCursor = (cursorX == column || (codePointWcWidth == 2 && cursorX == column + 1));
                final boolean insideSelection = column >= selx1 && column <= selx2;

                // Check if the measured text width for this code point is not the same as that expected by wcwidth().
                // This could happen for some fonts which are not truly monospace, or for more exotic characters such as
                // smileys which android font renders as wide.
                // If this is detected, we draw this code point scaled to match what wcwidth() expects.
                final float measuredCodePointWidth;
                if (codePoint < asciiMeasures.length) {
                    measuredCodePointWidth = asciiMeasures[codePoint];
                } else {
                    final int cachedBits = mCodePointWidthCache.get(codePoint, 0);
                    if (cachedBits != 0) {
                        measuredCodePointWidth = Float.intBitsToFloat(cachedBits);
                    } else {
                        measuredCodePointWidth = mTextPaint.measureText(line, currentCharIndex, charsForCodePoint);
                        mCodePointWidthCache.put(codePoint, Float.floatToRawIntBits(measuredCodePointWidth));
                    }
                }
                final boolean fontWidthMismatch = Math.abs(measuredCodePointWidth / mFontWidth - codePointWcWidth) > 0.01;

                // Only break the text run when the width-mismatch status *changes*.
                // Breaking whenever either side is mismatched (old behavior) makes every
                // CJK character its own run — fallback CJK glyphs never match the expected
                // 2-cell width exactly — costing a canvas save/scale/restore + drawTextRun
                // per character. Consecutive similar-ratio chars (runs of CJK) safely share
                // one scaled run. Normal chars are still separated from mismatched ones so
                // they are never distorted by the scale.
                if (style != lastRunStyle || insideCursor != lastRunInsideCursor || insideSelection != lastRunInsideSelection || fontWidthMismatch != lastRunFontWidthMismatch) {
                    if (column == 0 || column == lastRunStartColumn) {
                        // Skip first column as there is nothing to draw, just record the current style.
                    } else {
                        final int columnWidthSinceLastRun = column - lastRunStartColumn;
                        final int charsSinceLastRun = currentCharIndex - lastRunStartIndex;
                        int cursorColor = lastRunInsideCursor ? mEmulator.mColors.mCurrentColors[TextStyle.COLOR_INDEX_CURSOR] : 0;
                        boolean invertCursorTextColor = false;
                        if (lastRunInsideCursor && cursorShape == TerminalEmulator.TERMINAL_CURSOR_STYLE_BLOCK) {
                            invertCursorTextColor = true;
                        }
                        drawTextRun(canvas, line, palette, heightOffset, lastRunStartColumn, columnWidthSinceLastRun,
                            lastRunStartIndex, charsSinceLastRun, measuredWidthForRun,
                            cursorColor, cursorShape, lastRunStyle, reverseVideo || invertCursorTextColor || lastRunInsideSelection);
                    }
                    measuredWidthForRun = 0.f;
                    lastRunStyle = style;
                    lastRunInsideCursor = insideCursor;
                    lastRunInsideSelection = insideSelection;
                    lastRunStartColumn = column;
                    lastRunStartIndex = currentCharIndex;
                    lastRunFontWidthMismatch = fontWidthMismatch;
                }
                measuredWidthForRun += measuredCodePointWidth;
                column += codePointWcWidth;
                currentCharIndex += charsForCodePoint;
                if (!simpleRow) {
                    while (currentCharIndex < charsUsedInLine && WcWidth.width(line, currentCharIndex) <= 0) {
                        // Eat combining chars so that they are treated as part of the last non-combining code point,
                        // instead of e.g. being considered inside the cursor in the next run.
                        currentCharIndex += Character.isHighSurrogate(line[currentCharIndex]) ? 2 : 1;
                    }
                }
            }

            final int columnWidthSinceLastRun = columns - lastRunStartColumn;
            final int charsSinceLastRun = currentCharIndex - lastRunStartIndex;
            int cursorColor = lastRunInsideCursor ? mEmulator.mColors.mCurrentColors[TextStyle.COLOR_INDEX_CURSOR] : 0;
            boolean invertCursorTextColor = false;
            if (lastRunInsideCursor && cursorShape == TerminalEmulator.TERMINAL_CURSOR_STYLE_BLOCK) {
                invertCursorTextColor = true;
            }
            drawTextRun(canvas, line, palette, heightOffset, lastRunStartColumn, columnWidthSinceLastRun, lastRunStartIndex, charsSinceLastRun,
                measuredWidthForRun, cursorColor, cursorShape, lastRunStyle, reverseVideo || invertCursorTextColor || lastRunInsideSelection);
        }

        // 行尾仍挂着的位图 run
        flushSixelRun(canvas);
    }

    /**
     * 合并一条连续位图 run 的 drawBitmap:一次调用画整行区间,而不是逐 cell。
     * srcRect = run 中拼接后的 bitmap 区域,destRect = 屏上的行区域(同当前逐 cell 画法一致)。
     */
    private void flushSixelRun(Canvas canvas) {
        if (bmpRunLen <= 0) return;
        if (bmpRunBitmap != null) {
            bmpRunSrcRect.set((int) (bmpRunX0 * bmpRunCellW), (int) (bmpRunY0 * bmpRunCellH),
                    (int) ((bmpRunX0 + bmpRunLen) * bmpRunCellW), (int) ((bmpRunY0 + 1) * bmpRunCellH));
            bmpRunDestRect.set(bmpRunStartCol * mFontWidth, bmpRunTop,
                    (bmpRunStartCol + bmpRunLen) * mFontWidth, bmpRunTop + mFontLineSpacing);
            canvas.drawBitmap(bmpRunBitmap, bmpRunSrcRect, bmpRunDestRect, null);
        }
        bmpRunLen = 0;
        // The bitmap map (TerminalBuffer.mTerminalBitmaps) is the owner of the image.
        // Keeping a reference here between frames would pin a large bitmap after its
        // cells scrolled away and the map entry was collected.
        bmpRunBitmap = null;
    }

    private void applyPaintColor(int color) {
        if (mLastPaintColor != color) {
            mTextPaint.setColor(color);
            mLastPaintColor = color;
        }
    }

    private void applyTextAttributes(boolean bold, boolean underline, boolean italic, boolean strikeThrough) {
        if (mLastFakeBoldText != bold) {
            mTextPaint.setFakeBoldText(bold);
            mLastFakeBoldText = bold;
        }
        if (mLastUnderlineText != underline) {
            mTextPaint.setUnderlineText(underline);
            mLastUnderlineText = underline;
        }
        float skewX = italic ? -0.35f : 0.f;
        if (mLastTextSkewX != skewX) {
            mTextPaint.setTextSkewX(skewX);
            mLastTextSkewX = skewX;
        }
        if (mLastStrikeThruText != strikeThrough) {
            mTextPaint.setStrikeThruText(strikeThrough);
            mLastStrikeThruText = strikeThrough;
        }
    }

    private void drawTextRun(Canvas canvas, char[] text, int[] palette, float y, int startColumn, int runWidthColumns,
                             int startCharIndex, int runWidthChars, float mes, int cursor, int cursorStyle,
                             long textStyle, boolean reverseVideo) {
        int foreColor = TextStyle.decodeForeColor(textStyle);
        final int effect = TextStyle.decodeEffect(textStyle);
        int backColor = TextStyle.decodeBackColor(textStyle);
        final boolean bold = (effect & (TextStyle.CHARACTER_ATTRIBUTE_BOLD | TextStyle.CHARACTER_ATTRIBUTE_BLINK)) != 0;
        final boolean underline = (effect & TextStyle.CHARACTER_ATTRIBUTE_UNDERLINE) != 0;
        final boolean italic = (effect & TextStyle.CHARACTER_ATTRIBUTE_ITALIC) != 0;
        final boolean strikeThrough = (effect & TextStyle.CHARACTER_ATTRIBUTE_STRIKETHROUGH) != 0;
        final boolean dim = (effect & TextStyle.CHARACTER_ATTRIBUTE_DIM) != 0;

        if ((foreColor & 0xff000000) != 0xff000000) {
            // Let bold have bright colors if applicable (one of the first 8):
            if (bold && foreColor >= 0 && foreColor < 8) foreColor += 8;
            foreColor = palette[foreColor];
        }

        if ((backColor & 0xff000000) != 0xff000000) {
            backColor = palette[backColor];
        }

        // Reverse video here if _one and only one_ of the reverse flags are set:
        final boolean reverseVideoHere = reverseVideo ^ (effect & (TextStyle.CHARACTER_ATTRIBUTE_INVERSE)) != 0;
        if (reverseVideoHere) {
            int tmp = foreColor;
            foreColor = backColor;
            backColor = tmp;
        }

        float left = startColumn * mFontWidth;
        float right = left + runWidthColumns * mFontWidth;

        mes = mes / mFontWidth;
        boolean savedMatrix = false;
        if (Math.abs(mes - runWidthColumns) > 0.01) {
            canvas.save();
            canvas.scale(runWidthColumns / mes, 1.f);
            left *= mes / runWidthColumns;
            right *= mes / runWidthColumns;
            savedMatrix = true;
        }

        if (backColor != palette[TextStyle.COLOR_INDEX_BACKGROUND]) {
            // Only draw non-default background.
            applyPaintColor(backColor);
            canvas.drawRect(left, y - mFontLineSpacingAndAscent + mFontAscent, right, y, mTextPaint);
        }

        if (cursor != 0) {
            applyPaintColor(cursor);
            float cursorHeight = mFontLineSpacingAndAscent - mFontAscent;
            if (cursorStyle == TerminalEmulator.TERMINAL_CURSOR_STYLE_UNDERLINE) cursorHeight /= 4.f;
            else if (cursorStyle == TerminalEmulator.TERMINAL_CURSOR_STYLE_BAR) right -= (((right - left) * 3) / 4.f);
            canvas.drawRect(left, y - cursorHeight, right, y, mTextPaint);
        }

        if ((effect & TextStyle.CHARACTER_ATTRIBUTE_INVISIBLE) == 0) {
            if (dim) {
                int red = (0xFF & (foreColor >> 16));
                int green = (0xFF & (foreColor >> 8));
                int blue = (0xFF & foreColor);
                // Dim color handling used by libvte which in turn took it from xterm
                // (https://bug735245.bugzilla-attachments.gnome.org/attachment.cgi?id=284267):
                red = red * 2 / 3;
                green = green * 2 / 3;
                blue = blue * 2 / 3;
                foreColor = 0xFF000000 + (red << 16) + (green << 8) + blue;
            }

            applyTextAttributes(bold, underline, italic, strikeThrough);
            applyPaintColor(foreColor);

            // The text alignment is the default Paint.Align.LEFT.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                canvas.drawTextRun(text, startCharIndex, runWidthChars, startCharIndex, runWidthChars, left, y - mFontLineSpacingAndAscent, false, mTextPaint);
            } else {
                canvas.drawText(text, startCharIndex, runWidthChars, left, y - mFontLineSpacingAndAscent, mTextPaint);
            }
        }

        if (savedMatrix) canvas.restore();
    }

    public float getFontWidth() {
        return mFontWidth;
    }

    public int getFontLineSpacing() {
        return mFontLineSpacing;
    }
}
