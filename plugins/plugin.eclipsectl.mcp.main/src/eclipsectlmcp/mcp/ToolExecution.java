package eclipsectlmcp.mcp;

import java.util.concurrent.Callable;
import java.util.concurrent.atomic.AtomicBoolean;

import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.core.runtime.OperationCanceledException;

/**
 * Explicit error status and cancellation of a single tool invocation, independent of its text.
 * <p>
 * The status travels with the invocation: {@link #propagate} carries it to the Eclipse UI thread, and
 * {@link #monitor()} exposes the cancellation to Eclipse APIs (JDT searches, refactoring checks, text search) so
 * they stop once the MCP time limit has elapsed instead of running on in the background.
 */
public final class ToolExecution
{
    public record Result(Object value, boolean isError) {}

    /** Cancellation requested for one invocation, for example by {@link ToolExecutor} when its time limit elapses. */
    public static final class Cancellation
    {
        private volatile boolean cancelled;

        public void cancel()
        {
            cancelled = true;
        }

        public boolean isCancelled()
        {
            return cancelled;
        }
    }

    private record Context(AtomicBoolean error, Cancellation cancellation) {}

    private static final ThreadLocal<Context> CURRENT = new ThreadLocal<>();

    private ToolExecution() {}

    public static Result capture(Callable<?> action) throws Exception
    {
        return capture(new Cancellation(), action);
    }

    /** Runs {@code action} as one invocation whose cancellation is controlled by {@code cancellation}. */
    public static Result capture(Cancellation cancellation, Callable<?> action) throws Exception
    {
        Context previous = CURRENT.get();
        Context context = new Context(new AtomicBoolean(), cancellation);
        CURRENT.set(context);
        try
        {
            Object value = action.call();
            return new Result(value, context.error().get());
        }
        finally
        {
            restore(previous);
        }
    }

    /** Marks a business failure while preserving the service's human-readable contract. */
    public static String error(String message)
    {
        Context context = CURRENT.get();
        if (context != null)
            context.error().set(true);
        return message;
    }

    /** Whether the current invocation was cancelled; {@code false} outside a tool invocation. */
    public static boolean isCancelled()
    {
        Context context = CURRENT.get();
        return context != null && context.cancellation().isCancelled();
    }

    /** Throws {@link OperationCanceledException} when the current invocation was cancelled. */
    public static void checkCancelled()
    {
        if (isCancelled())
            throw new OperationCanceledException("The tool invocation was cancelled (time limit elapsed).");
    }

    /**
     * A progress monitor reporting the cancellation of the current invocation, usable from any thread.
     * Outside a tool invocation it behaves like a {@link NullProgressMonitor}. {@link IProgressMonitor#setCanceled}
     * still works, so a caller can also stop an operation itself (for example once enough results were found).
     */
    public static IProgressMonitor monitor()
    {
        Context context = CURRENT.get();
        Cancellation cancellation = context == null ? null : context.cancellation();
        return new NullProgressMonitor()
        {
            @Override
            public boolean isCanceled()
            {
                return super.isCanceled() || cancellation != null && cancellation.isCancelled();
            }
        };
    }

    /** Carries invocation status and cancellation across the Eclipse UI thread boundary. */
    public static Runnable propagate(Runnable action)
    {
        Context context = CURRENT.get();
        return () -> {
            Context previous = CURRENT.get();
            restore(context);
            try
            {
                action.run();
            }
            finally
            {
                restore(previous);
            }
        };
    }

    private static void restore(Context context)
    {
        if (context == null)
            CURRENT.remove();
        else
            CURRENT.set(context);
    }
}
