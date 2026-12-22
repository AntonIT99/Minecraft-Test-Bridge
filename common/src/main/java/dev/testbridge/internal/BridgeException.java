package dev.testbridge.internal;

/**
 * A failure with an HTTP status attached, so a handler can say "no world loaded" as a 409 instead
 * of a 500 and a driving script can tell a wrong request from a broken bridge.
 */
public final class BridgeException extends RuntimeException
{
    private static final long serialVersionUID = 1L;

    private final int status;

    public BridgeException(int status, String message)
    {
        super(message);
        this.status = status;
    }

    public BridgeException(int status, String message, Throwable cause)
    {
        super(message, cause);
        this.status = status;
    }

    public int status()
    {
        return status;
    }
}
