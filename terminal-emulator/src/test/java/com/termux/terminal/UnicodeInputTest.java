package com.termux.terminal;

import java.io.UnsupportedEncodingException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

public class UnicodeInputTest extends TerminalTestCase {

	private static TerminalEmulator newEmulator(int columns, int rows) {
		return new TerminalEmulator(new TerminalTestCase.MockTerminalOutput(), columns, rows,
			TerminalTestCase.INITIAL_CELL_WIDTH_PIXELS, TerminalTestCase.INITIAL_CELL_HEIGHT_PIXELS, rows * 2, null);
	}

	private static void assertSameTerminalState(TerminalEmulator expected, TerminalEmulator actual) {
		assertEquals(expected.getCursorRow(), actual.getCursorRow());
		assertEquals(expected.getCursorCol(), actual.getCursorCol());
		assertEquals(expected.isAlternateBufferActive(), actual.isAlternateBufferActive());
		TerminalBuffer eBuffer = expected.getScreen();
		TerminalBuffer aBuffer = actual.getScreen();
		int transcriptRows = eBuffer.getActiveTranscriptRows();
		assertEquals(transcriptRows, aBuffer.getActiveTranscriptRows());
		for (int row = -transcriptRows; row < expected.mRows; row++) {
			TerminalRow eRow = eBuffer.allocateFullLineIfNecessary(eBuffer.externalToInternalRow(row));
			TerminalRow aRow = aBuffer.allocateFullLineIfNecessary(aBuffer.externalToInternalRow(row));
			String prefix = "row=" + row;
			assertEquals(prefix + " spaceUsed", eRow.getSpaceUsed(), aRow.getSpaceUsed());
			assertEquals(prefix + " lineWrap", eBuffer.getLineWrap(row), aBuffer.getLineWrap(row));
			assertEquals(prefix + " wideFlag", eRow.hasOnlyOneWidthChars(), aRow.hasOnlyOneWidthChars());
			assertEquals(prefix + " bitmap", eRow.mHasTerminalBitmap, aRow.mHasTerminalBitmap);
			assertTrue(prefix + " styles", Arrays.equals(eRow.mStyle, aRow.mStyle));
			int used = eRow.getSpaceUsed();
			for (int i = 0; i < used; i++) {
				assertEquals(prefix + " char=" + i, eRow.mText[i], aRow.mText[i]);
			}
			for (int column = 0; column <= expected.mColumns; column++) {
				assertEquals(prefix + " findStartOfColumn=" + column,
					eRow.findStartOfColumn(column), aRow.findStartOfColumn(column));
			}
		}
	}

	private static void assertAppendMatchesByteByByte(int columns, int rows, byte[] input) {
		TerminalEmulator fast = newEmulator(columns, rows);
		TerminalEmulator slow = newEmulator(columns, rows);
		fast.append(input, input.length);
		byte[] single = new byte[1];
		for (byte b : input) {
			single[0] = b;
			slow.append(single, 1);
		}
		assertSameTerminalState(slow, fast);
	}

	public void testWideUtf8FastPathMatchesSlowPath() {
		assertAppendMatchesByteByByte(7, 3,
			"A中文B测试中文字\033[31m红色\033[0m123中".getBytes(StandardCharsets.UTF_8));
		// Fill lines exactly, wrap, and scroll with wide characters.
		assertAppendMatchesByteByByte(5, 2, "中文中文中文中文中文中文中".getBytes(StandardCharsets.UTF_8));
		// Styled wide text, vertical scroll region, and a wide char at the last column.
		assertAppendMatchesByteByByte(8, 4,
			"\033[1;31m中文ab测试\033[0m\r\n\033[2;4r\033[2;1H中文体外边\033[2;8H中".getBytes(StandardCharsets.UTF_8));
		// Combining chars and line-drawing charset disable the fast path where appropriate.
		assertAppendMatchesByteByByte(6, 3,
			"中\u0302a中\033(0lqqk\033(B\033[4h中文\033[4l中".getBytes(StandardCharsets.UTF_8));
		// Non-BMP wide chars, overlong encodings, malformed sequences, and surrogates.
		byte[] mixed = new byte[]{
			(byte) 0xE4, (byte) 0xB8, (byte) 0xAD, // 中
			(byte) 0xE4, 'A',
			(byte) 0xE0, (byte) 0x80, (byte) 0x80,
			(byte) 0xED, (byte) 0xA0, (byte) 0x80,
			(byte) 0xF0, (byte) 0xA0, (byte) 0x80, (byte) 0x80, // U+20000
			(byte) 0xE6, (byte) 0x96, (byte) 0x87
		};
		assertAppendMatchesByteByByte(6, 3, mixed);
		// Auto-wrap disabled.
		assertAppendMatchesByteByByte(4, 2, "\033[?7l中文枝中a".getBytes(StandardCharsets.UTF_8));
	}

	public void testIllFormedUtf8SuccessorByteNotConsumed() throws Exception {
		// The Unicode Standard Version 6.2 – Core Specification (http://www.unicode.org/versions/Unicode6.2.0/ch03.pdf):
		// "If the converter encounters an ill-formed UTF-8 code unit sequence which starts with a valid first byte, but which does not
		// continue with valid successor bytes (see Table 3-7), it must not consume the successor bytes as part of the ill-formed
		// subsequence whenever those successor bytes themselves constitute part of a well-formed UTF-8 code unit subsequence."
		withTerminalSized(5, 5);
		mTerminal.append(new byte[]{(byte) 0b11101111, (byte) 'a'}, 2);
		assertLineIs(0, ((char) TerminalEmulator.UNICODE_REPLACEMENT_CHAR) + "a   ");

		// https://code.google.com/p/chromium/issues/detail?id=212704
		byte[] input = new byte[]{
				(byte) 0x61, (byte) 0xF1,
				(byte) 0x80, (byte) 0x80,
				(byte) 0xe1, (byte) 0x80,
				(byte) 0xc2, (byte) 0x62,
				(byte) 0x80, (byte) 0x63,
				(byte) 0x80, (byte) 0xbf,
				(byte) 0x64
		};
		withTerminalSized(10, 2);
		mTerminal.append(input, input.length);
		assertLinesAre("a\uFFFD\uFFFD\uFFFDb\uFFFDc\uFFFD\uFFFDd", "          ");

		// Surrogate pairs.
		withTerminalSized(5, 2);
		input = new byte[]{
				(byte) 0xed, (byte) 0xa0,
				(byte) 0x80, (byte) 0xed,
				(byte) 0xad, (byte) 0xbf,
				(byte) 0xed, (byte) 0xae,
				(byte) 0x80, (byte) 0xed,
				(byte) 0xbf, (byte) 0xbf
		};
		mTerminal.append(input, input.length);
		assertLinesAre("\uFFFD\uFFFD\uFFFD\uFFFD ", "     ");

		// https://bugzilla.mozilla.org/show_bug.cgi?id=746900: "with this patch 0xe0 0x80 is decoded as two U+FFFDs,
		// but 0xe0 0xa0 is decoded as a single U+FFFD, and this is correct according to the "Best Practices", but IE
		// and Chrome (Version 22.0.1229.94) decode both of them as two U+FFFDs. Opera 12.11 decodes both of them as
		// one U+FFFD".
		withTerminalSized(5, 2);
		input = new byte[]{(byte) 0xe0, (byte) 0xa0, ' '};
		mTerminal.append(input, input.length);
		assertLinesAre("\uFFFD    ", "     ");

		// withTerminalSized(5, 2);
		// input = new byte[]{(byte) 0xe0, (byte) 0x80, 'a'};
		// mTerminal.append(input, input.length);
		// assertLinesAre("\uFFFD\uFFFDa  ", "     ");
	}

	public void testUnassignedCodePoint() throws UnsupportedEncodingException {
		withTerminalSized(3, 3);
		// UTF-8 for U+C2541, an unassigned code point:
		byte[] b = new byte[]{(byte) 0xf3, (byte) 0x82, (byte) 0x95, (byte) 0x81};
		mTerminal.append(b, b.length);
		enterString("Y");
		assertEquals(1, Character.charCount(TerminalEmulator.UNICODE_REPLACEMENT_CHAR));
		assertLineStartsWith(0, TerminalEmulator.UNICODE_REPLACEMENT_CHAR, (int) 'Y', ' ');
	}

	public void testStuff() {
		withTerminalSized(80, 24);
		byte[] b = new byte[]{(byte) 0xf3, (byte) 0x82, (byte) 0x95, (byte) 0x81, (byte) 0x61, (byte) 0x38, (byte) 0xe7, (byte) 0x8f,
				(byte) 0xae, (byte) 0xc2, (byte) 0x9f, (byte) 0xe8, (byte) 0xa0, (byte) 0x9f, (byte) 0xe8, (byte) 0x8c, (byte) 0xa4,
				(byte) 0xed, (byte) 0x93, (byte) 0x89, (byte) 0xef, (byte) 0xbf, (byte) 0xbd, (byte) 0x42, (byte) 0xc2, (byte) 0x9b,
				(byte) 0xe6, (byte) 0x87, (byte) 0x89, (byte) 0x5a};
		mTerminal.append(b, b.length);
	}

	public void testSimpleCombining() throws Exception {
		withTerminalSized(3, 2).enterString(" a\u0302 ").assertLinesAre(" a\u0302 ", "   ");
	}

	public void testCombiningCharacterInFirstColumn() throws Exception {
		withTerminalSized(5, 3).enterString("test\r\nhi\r\n").assertLinesAre("test ", "hi   ", "     ");

		// U+0302 is COMBINING CIRCUMFLEX ACCENT. Test case from mosh (http://mosh.mit.edu/).
		withTerminalSized(5, 5).enterString("test\r\nabc\r\n\u0302\r\ndef\r\n");
		assertLinesAre("test ", "abc  ", " \u0302    ", "def  ", "     ");
	}

	public void testCombiningCharacterInLastColumn() throws Exception {
		withTerminalSized(3, 2).enterString("  a\u0302").assertLinesAre("  a\u0302", "   ");
		withTerminalSized(3, 2).enterString("  à̲").assertLinesAre("  à̲", "   ");
		withTerminalSized(3, 2).enterString("Aà̲F").assertLinesAre("Aà̲F", "   ");
	}

	public void testWideCharacterInLastColumn() throws Exception {
		withTerminalSized(3, 2).enterString("  枝\u0302").assertLinesAre("   ", "枝\u0302 ");

		withTerminalSized(3, 2).enterString(" 枝").assertLinesAre(" 枝", "   ").assertCursorAt(0, 2);
		enterString("a").assertLinesAre(" 枝", "a  ");
	}

	public void testWideCharacterDeletion() throws Exception {
		// CSI Ps D Cursor Backward Ps Times
		withTerminalSized(3, 2).enterString("枝\033[Da").assertLinesAre(" a ", "   ");
		withTerminalSized(3, 2).enterString("枝\033[2Da").assertLinesAre("a  ", "   ");
		withTerminalSized(3, 2).enterString("枝\033[2D枝").assertLinesAre("枝 ", "   ");
		withTerminalSized(3, 2).enterString("枝\033[1D枝").assertLinesAre(" 枝", "   ");
		withTerminalSized(5, 2).enterString(" 枝 \033[Da").assertLinesAre(" 枝a ", "     ");
		withTerminalSized(5, 2).enterString("a \033[D\u0302").assertLinesAre("a\u0302    ", "     ");
		withTerminalSized(5, 2).enterString("枝 \033[D\u0302").assertLinesAre("枝\u0302   ", "     ");
		enterString("Z").assertLinesAre("枝\u0302Z  ", "     ");
		enterString("\033[D ").assertLinesAre("枝\u0302   ", "     ");
		// Go back two columns, standing at the second half of the wide character:
		enterString("\033[2DU").assertLinesAre(" U   ", "     ");
	}

	public void testWideCharOverwriting() {
		withTerminalSized(3, 2).enterString("abc\033[3D枝").assertLinesAre("枝c", "   ");
	}

	public void testOverlongUtf8Encoding() throws Exception {
		// U+0020 should be encoded as 0x20, 0xc0 0xa0 is an overlong encoding
		// so should be replaced with the replacement char U+FFFD.
		withTerminalSized(5, 5).mTerminal.append(new byte[]{(byte) 0xc0, (byte) 0xa0, 'Y'}, 3);
		assertLineIs(0, "\uFFFDY   ");
	}

	public void testWideCharacterWithoutWrapping() throws Exception {
		// With wraparound disabled. The behaviour when a wide character is output with cursor in
		// the last column when autowrap is disabled is not obvious, but we expect the wide
		// character to be ignored here.
		withTerminalSized(3, 3).enterString("\033[?7l").enterString("枝枝枝").assertLinesAre("枝 ", "   ", "   ");
		enterString("a枝").assertLinesAre("枝a", "   ", "   ");
	}

}
