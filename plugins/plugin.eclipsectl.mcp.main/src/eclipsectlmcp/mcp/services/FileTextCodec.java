package eclipsectlmcp.mcp.services;

import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/**
 * Decodes and re-encodes file bytes without altering the byte order mark or the declared encoding.
 * The BOM is kept apart from the text, so edited text never contains it and writes restore it.
 */
record FileTextCodec(Charset charset, byte[] bom)
{
    private static final byte[] NO_BOM = {};
    private static final byte[] UTF8_BOM = { (byte) 0xEF, (byte) 0xBB, (byte) 0xBF };
    private static final byte[] UTF16BE_BOM = { (byte) 0xFE, (byte) 0xFF };
    private static final byte[] UTF16LE_BOM = { (byte) 0xFF, (byte) 0xFE };

    /** Chooses the codec from the Eclipse charset and the BOM actually present on disk. */
    static FileTextCodec of(String charsetName, byte[] bytes)
    {
        Charset declared = Charset.forName(charsetName);
        if (StandardCharsets.UTF_8.equals(declared) && startsWith(bytes, UTF8_BOM))
            return new FileTextCodec(StandardCharsets.UTF_8, UTF8_BOM);
        boolean utf16 = StandardCharsets.UTF_16.equals(declared) || StandardCharsets.UTF_16BE.equals(declared)
                || StandardCharsets.UTF_16LE.equals(declared);
        if (utf16 && startsWith(bytes, UTF16BE_BOM))
            return new FileTextCodec(StandardCharsets.UTF_16BE, UTF16BE_BOM);
        if (utf16 && startsWith(bytes, UTF16LE_BOM))
            return new FileTextCodec(StandardCharsets.UTF_16LE, UTF16LE_BOM);
        // Java's UTF-16 encoder always writes a BOM; without one on disk the file is big-endian.
        if (StandardCharsets.UTF_16.equals(declared))
            return new FileTextCodec(StandardCharsets.UTF_16BE, NO_BOM);
        return new FileTextCodec(declared, NO_BOM);
    }

    /** Lenient decoding of the text after the BOM; malformed input becomes U+FFFD. */
    String decode(byte[] bytes)
    {
        return new String(bytes, bom.length, bytes.length - bom.length, charset);
    }

    /** True when decoding then encoding reproduces the bytes exactly (no malformed or unmappable input). */
    boolean roundTrips(byte[] bytes, String text)
    {
        try
        {
            return Arrays.equals(bytes, encode(text));
        }
        catch (CharacterCodingException e)
        {
            return false;
        }
    }

    /** Strict encoding: refuses characters the charset cannot represent instead of writing '?'. */
    byte[] encode(String text) throws CharacterCodingException
    {
        ByteBuffer encoded = charset.newEncoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .encode(CharBuffer.wrap(text));
        byte[] result = new byte[bom.length + encoded.remaining()];
        System.arraycopy(bom, 0, result, 0, bom.length);
        encoded.get(result, bom.length, encoded.remaining());
        return result;
    }

    boolean hasBom()
    {
        return bom.length > 0;
    }

    private static boolean startsWith(byte[] bytes, byte[] prefix)
    {
        return bytes.length >= prefix.length && Arrays.equals(bytes, 0, prefix.length, prefix, 0, prefix.length);
    }
}
