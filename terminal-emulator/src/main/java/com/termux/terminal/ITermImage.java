package com.termux.terminal;

import android.util.Base64;

import java.util.Arrays;

/**
 * An iTerm image received via `OSC 1337`.
 *
 * - https://iterm2.com/documentation-images.html
 */
public class ITermImage {

    public static final String LOG_TAG = "ITermImage";



    /** The {@link Enum} that defines {@link ITermImage} state. */
    public enum ImageState {

        INIT("init", 0),
        ARGUMENTS_READ("arguments_read", 1),
        IMAGE_READING("image_reading", 2),
        IMAGE_READ("image_read", 3),
        IMAGE_DECODED("image_decoded", 4),
        FAILED("Failed", 5);

        private final String name;
        private final int value;

        ImageState(final String name, final int value) {
            this.name = name;
            this.value = value;
        }

        public String getName() {
            return name;
        }

        public int getValue() {
            return value;
        }

    }



    protected final TerminalSessionClient mClient;

    protected final boolean mIsMultipart;

    protected int mWidth = -1;
    protected int mHeight = -1;

    protected boolean mInline = false;

    protected boolean mPreserveAspectRatio = true;

    /** Base64 chars received but not decoded yet (less than a 4-char group after a flush). */
    protected final StringBuilder mEncodedRemainder = new StringBuilder(8);

    /** Decoded bytes accumulated while the image is being read, finalized into
     *  {@link #mDecodedImage} by {@link #decodeImage()}. */
    protected byte[] mDecodedBuffer;
    protected int mDecodedLength;
    protected byte[] mDecodedImage;

    /** Decode the base64 payload in bounded slices as it arrives, so the full encoded
     *  image is never kept in memory (it used to be accumulated in a StringBuilder and
     *  copied again by toString() before decoding). Must be a multiple of 4. */
    private static final int DECODE_CHUNK_SIZE = 64 * 1024;

    /** The current state of the {@link ImageState}. */
    protected ImageState mCurrentState = ImageState.INIT;
    /** The previous state of the {@link ImageState}. */
    protected ImageState mPreviousState = ImageState.INIT;



    protected ITermImage(TerminalSessionClient client, boolean isMultiPart) {
        mClient = client;

        mIsMultipart = isMultiPart;
    }



    public TerminalSessionClient getClient() {
        return mClient;
    }


    public boolean isMultipart() {
        return mIsMultipart;
    }


    public int getWidth() {
        return mWidth;
    }

    public int getHeight() {
        return mHeight;
    }


    public boolean isInline() {
        return mInline;
    }


    public boolean shouldPreserveAspectRatio() {
        return mPreserveAspectRatio;
    }


    /** The not-yet-decoded base64 remainder. The full encoded image is no longer kept:
     *  it is decoded incrementally as parts arrive. */
    public String getEncodedImage() {
        return mEncodedRemainder.toString();
    }

    public byte[] getDecodedImage() {
        return mDecodedImage;
    }


    public synchronized ImageState getCurrentState() {
        return mCurrentState;
    }

    public synchronized ImageState getPreviousState() {
        return mPreviousState;
    }


    protected synchronized boolean setState(ImageState newState) {
        // The state transition cannot go back or change if already at `ImageState.IMAGE_DECODED`
        if (newState.getValue() < mCurrentState.getValue() || mCurrentState == ImageState.IMAGE_DECODED) {
            Logger.logError(mClient, LOG_TAG,
                "Invalid image state transition from \"" + mCurrentState.getName() + "\" to " +  "\"" + newState.getName() + "\"");
            return false;
        }

        // The `ImageState.FAILED` can be set again, like to add more errors, but we don't update
        // `mPreviousState` with the `mCurrentState` value if its at `ImageState.FAILED` to
        // preserve the last valid state.
        if (mCurrentState != ImageState.FAILED)
            mPreviousState = mCurrentState;

        mCurrentState = newState;
        return  true;
    }


    protected synchronized boolean setStateFailed(String error) {
        if (error != null) {
            Logger.logError(mClient, LOG_TAG, error);
        }
        return setState(ImageState.FAILED);
    }


    protected synchronized boolean ensureState(ImageState expectedState) {
        return ensureState(expectedState, null);
    }

    protected synchronized boolean ensureState(ImageState expectedState, String functionName) {
        if (mCurrentState != expectedState) {
            Logger.logError(mClient, LOG_TAG,
                "The current image state is \"" + mCurrentState.getName() + "\" but expected \"" + expectedState.getName() + "\"" +
                (functionName != null ? " while calling '" + functionName : "'") +
                " for " + (!mIsMultipart ? "singlepart" : "multipart") + " image");
            return false;
        }
        return true;
    }


    public synchronized boolean isArgumentsRead() {
        return mCurrentState == ImageState.ARGUMENTS_READ;
    }

    public synchronized boolean isImageReading() {
        return mCurrentState == ImageState.IMAGE_READING;
    }

    public synchronized boolean isImageRead() {
        return mCurrentState == ImageState.IMAGE_READ;
    }

    public synchronized boolean isImageDecoded() {
        return mCurrentState == ImageState.IMAGE_DECODED;
    }



    public synchronized int readArguments(TerminalEmulator terminalEmulator, StringBuilder oscArgs, int index) {
        if (!ensureState(ImageState.INIT, "ImageState.readArguments()")) {
            return -1;
        }

        boolean lastParam = false;
        while (index < oscArgs.length()) {
            char ch = oscArgs.charAt(index);
            // End of optional arguments.
            if (ch == ':' && !mIsMultipart) {
                break;
            } else if (ch == ' ') {
                index++;
                continue;
            }

            int keyEndIndex = oscArgs.indexOf("=", index);
            if (keyEndIndex == -1) {
                setStateFailed("The key for an argument not found after index " + index + " in osc argument string: " + oscArgs);
                return -1;
            }
            String argKey = oscArgs.substring(index, keyEndIndex);

            int valueEndIndex = oscArgs.indexOf(";", keyEndIndex);
            if (valueEndIndex == -1) {
                if (!mIsMultipart) {
                    // The last key value for `File=` command arguments may end with a colon `:` instead of a semi colon `;`.
                    valueEndIndex = oscArgs.indexOf(":", keyEndIndex);
                    if (valueEndIndex == -1) {
                        setStateFailed("The value for an argument not found after index " + index + " in osc argument string: " + oscArgs);
                        return -1;
                    } else {
                        index = valueEndIndex;
                        lastParam = true;
                    }
                } else {
                    // The last key value for `MultipartFile=` command arguments may end without a semi colon `;`.
                    valueEndIndex = oscArgs.length();
                    index = valueEndIndex;
                }
            } else {
                index = valueEndIndex + 1;
            }

            if (valueEndIndex <= keyEndIndex) {
                setStateFailed("The argument key end index " + keyEndIndex +
                    " is <= value end index " + valueEndIndex + " in osc argument string: " + oscArgs);
                return -1;
            }

            String argValue = oscArgs.substring(keyEndIndex + 1, valueEndIndex);

            if (argKey.equalsIgnoreCase("inline")) {
                mInline = argValue.equals("1");
            }
            else if (argKey.equalsIgnoreCase("preserveAspectRatio")) {
                mPreserveAspectRatio = !argValue.equals("0");
            }
            else if (argKey.equalsIgnoreCase("width")) {
                double factor = terminalEmulator.getCellWidthPixels();
                int intValueEndIndex = argValue.length();
                if (argValue.endsWith("px")) {
                    factor = 1;
                    intValueEndIndex -= 2;
                } else if (argValue.endsWith("%")) {
                    factor = 0.01 * terminalEmulator.getCellWidthPixels() * terminalEmulator.getColumns();
                    intValueEndIndex -= 1;
                }
                try {
                    mWidth = (int) (factor * Integer.parseInt(argValue.substring(0, intValueEndIndex)));
                } catch (Exception e) {
                }
            }
            else if (argKey.equalsIgnoreCase("height")) {
                double factor = terminalEmulator.getCellHeightPixels();
                int intValueEndIndex = argValue.length();
                if (argValue.endsWith("px")) {
                    factor = 1;
                    intValueEndIndex -= 2;
                } else if (argValue.endsWith("%")) {
                    factor = 0.01 * terminalEmulator.getCellHeightPixels() * terminalEmulator.getRows();
                    intValueEndIndex -= 1;
                }
                try {
                    mHeight = (int) (factor * Integer.parseInt(argValue.substring(0, intValueEndIndex)));
                } catch (Exception e) {
                }
            } else {
                // `name` and `size` keys are not supported.
            }

            if (lastParam) {
                break;
            }
        }

        setState(ImageState.ARGUMENTS_READ);

        return index;
    }


    public synchronized boolean readImage(StringBuilder oscArgs, int index) {
        if (!mIsMultipart) {
            if (!ensureState(ImageState.ARGUMENTS_READ, "ImageState.readImage()")) {
                return false;
            }

            if (index < oscArgs.length()) {
                int colonIndex = oscArgs.indexOf(":", index);
                if (colonIndex >= 0 && colonIndex + 1 < oscArgs.length()) {
                    setState(ImageState.IMAGE_READING);
                    int imageStartIndex = colonIndex + 1;

                    try {
                        appendEncodedData(oscArgs, imageStartIndex);
                    } catch (Throwable t) {
                        if (t instanceof OutOfMemoryError) System.gc();
                        setStateFailed("Collecting singlepart image" + " in osc argument string failed: " + t.getMessage());
                        return false;
                    }

                    setState(ImageState.IMAGE_READ);
                    return true;
                }
            }

            setStateFailed("Failed to read singlepart image from index " + index + " in osc argument string: " + oscArgs);
            return false;
        } else {
            if (mCurrentState != ImageState.IMAGE_READING &&
                !ensureState(ImageState.ARGUMENTS_READ, "ImageState.readImage()")) {
                return false;
            }

            // An empty `FilePart=` command could be received as well, so change state before `if` below.
            setState(ImageState.IMAGE_READING);

            if (index < oscArgs.length()) {
                try {
                    appendEncodedData(oscArgs, index);
                } catch (Throwable t) {
                    if (t instanceof OutOfMemoryError) System.gc();
                    setStateFailed("Collecting multipart image" + " in osc argument string failed: " + t.getMessage());
                    return false;
                }
                return true;
            }

            setStateFailed("Failed to read multipart image" + " in osc argument string: " + oscArgs);
            return false;
        }
    }

    /** Decode newly received base64 data right away instead of accumulating it, keeping
     *  peak memory at the decoded size instead of encoded + copied + decoded. */
    private void appendEncodedData(StringBuilder oscArgs, int index) {
        final int length = oscArgs.length();

        // Fast path: no whitespace to strip and no partial group left over.
        if (mEncodedRemainder.length() == 0 && !containsWhitespace(oscArgs, index, length)) {
            int offset = index;
            while (offset + 4 <= length) {
                int slice = Math.min(length - offset, DECODE_CHUNK_SIZE) & ~3;
                if (slice < 4) break;
                appendDecoded(Base64.decode(oscArgs.substring(offset, offset + slice), Base64.DEFAULT));
                offset += slice;
            }
            if (offset < length) mEncodedRemainder.append(oscArgs, offset, length);
            return;
        }

        // Slow path: Base64.DEFAULT ignores whitespace, so strip it while keeping
        // 4-char groups aligned across parts.
        for (int i = index; i < length; i++) {
            char c = oscArgs.charAt(i);
            if (c == '\n' || c == '\r' || c == ' ' || c == '\t') continue;
            mEncodedRemainder.append(c);
            if (mEncodedRemainder.length() >= DECODE_CHUNK_SIZE) flushEncodedGroups(false);
        }
    }

    private static boolean containsWhitespace(StringBuilder oscArgs, int index, int length) {
        for (int i = index; i < length; i++) {
            char c = oscArgs.charAt(i);
            if (c == '\n' || c == '\r' || c == ' ' || c == '\t') return true;
        }
        return false;
    }

    /** Decode complete 4-char groups from the remainder. If {@code endOfImage}, pad and
     *  decode the last partial group too. */
    private void flushEncodedGroups(boolean endOfImage) {
        if (endOfImage) {
            while (mEncodedRemainder.length() % 4 != 0) mEncodedRemainder.append('=');
        }
        while (mEncodedRemainder.length() >= 4) {
            int slice = Math.min(mEncodedRemainder.length(), DECODE_CHUNK_SIZE) & ~3;
            if (slice < 4) break;
            String chunk = mEncodedRemainder.substring(0, slice);
            mEncodedRemainder.delete(0, slice);
            appendDecoded(Base64.decode(chunk, Base64.DEFAULT));
        }
    }

    /** Append decoded bytes, growing geometrically. */
    private void appendDecoded(byte[] decoded) {
        if (decoded == null || decoded.length == 0) return;
        int needed = mDecodedLength + decoded.length;
        if (mDecodedBuffer == null) {
            mDecodedBuffer = new byte[Math.max(needed, 4096)];
        } else if (needed > mDecodedBuffer.length) {
            int newLength = Math.max(needed, mDecodedBuffer.length * 2);
            byte[] grown = new byte[newLength];
            System.arraycopy(mDecodedBuffer, 0, grown, 0, mDecodedLength);
            mDecodedBuffer = grown;
        }
        System.arraycopy(decoded, 0, mDecodedBuffer, mDecodedLength, decoded.length);
        mDecodedLength = needed;
    }

    public synchronized boolean setMultiPartImageRead() {
        if (!mIsMultipart) {
            Logger.logError(mClient, LOG_TAG, "Attempting to call 'ImageState.setMultiPartImageRead()' for a singlepart image");
            return false;
        }

        // A `FileEnd` command may have been received without a `FilePart=` command preceding it.
        if (!ensureState(ImageState.IMAGE_READING, "ImageState.setMultiPartImageRead()")) {
            return false;
        }

        setState(ImageState.IMAGE_READ);
        return true;
    }


    public synchronized boolean decodeImage() {
        if (!ensureState(ImageState.IMAGE_READ, "ImageState.decodeImage()")) {
            return false;
        }

        try {
            // Decode whatever is left (padding the last partial group).
            flushEncodedGroups(true);

            if (mDecodedLength < 1) {
                setStateFailed("Cannot decoded an empty image");
                return false;
            }

            // Exact-size array: BitmapFactory is given image.length as the data length.
            mDecodedImage = Arrays.copyOf(mDecodedBuffer, mDecodedLength);
            mDecodedBuffer = null;
            mDecodedLength = 0;

            if (mDecodedImage.length < 2) {
                setStateFailed("The decoded image is not valid: " + Arrays.toString(mDecodedImage));
                return false;
            }

            setState(ImageState.IMAGE_DECODED);
            return true;
        } catch (Throwable t) {
            if (t instanceof OutOfMemoryError) {
                Logger.logError(mClient, LOG_TAG, "Failed to decode image: " + t.getMessage());
                System.gc();
            } else {
                Logger.logStackTraceWithMessage(mClient, LOG_TAG, "Failed to decode image", t);
            }
            setStateFailed(null);
            return false;
        }
    }

}
