package eclipsectlmcp.mcp.services;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.CharacterCodingException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.runtime.CoreException;

/**
 * Version of a workspace file as read from disk: modification stamp, location, charset, SHA-256 of the bytes,
 * byte order mark and decoded text (without BOM). Writes compare the current file against this version.
 */
public record FileSnapshot(IFile file, long stamp, String location, String charset, byte[] digest,
        FileTextCodec codec, boolean exact, String text)
{
    /** Reads the disk contents, even when the workspace is out of sync, so external edits are visible. */
    public static FileSnapshot read(IFile file) throws CoreException
    {
        // Read the stamp first: a concurrent write then shows up as a stamp or digest mismatch.
        long stamp = file.getModificationStamp();
        String charset = file.getCharset();
        byte[] bytes;
        try (InputStream input = file.getContents(true))
        {
            bytes = input.readAllBytes();
        }
        catch (IOException e)
        {
            throw new IllegalStateException("Error: Cannot read '" + file.getFullPath() + "': " + e.getMessage(), e);
        }
        FileTextCodec codec = FileTextCodec.of(charset, bytes);
        String text = codec.decode(bytes);
        return new FileSnapshot(file, stamp, String.valueOf(file.getLocationURI()), charset, sha256(bytes), codec,
                codec.roundTrips(bytes, text), text);
    }

    /** True when both snapshots describe the same file version (stamp, location, charset and bytes). */
    public boolean sameVersion(FileSnapshot other)
    {
        return file.equals(other.file) && stamp == other.stamp && location.equals(other.location)
                && charset.equals(other.charset) && Arrays.equals(digest, other.digest);
    }

    /** Encodes new text with this file's charset and BOM; refuses characters the charset cannot represent. */
    public byte[] encode(String newText)
    {
        try
        {
            return codec.encode(newText);
        }
        catch (CharacterCodingException e)
        {
            throw new IllegalStateException("Error: The new content of '" + file.getFullPath()
                    + "' contains characters that cannot be encoded in " + charset + ". No changes were written.", e);
        }
    }

    public boolean hasBom()
    {
        return codec.hasBom();
    }

    static byte[] sha256(byte[] bytes)
    {
        try
        {
            return MessageDigest.getInstance("SHA-256").digest(bytes);
        }
        catch (NoSuchAlgorithmException e)
        {
            throw new IllegalStateException(e);
        }
    }
}
