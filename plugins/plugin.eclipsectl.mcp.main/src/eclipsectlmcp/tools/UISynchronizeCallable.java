package eclipsectlmcp.tools;

import java.util.Objects;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import org.eclipse.core.runtime.OperationCanceledException;
import org.eclipse.e4.core.di.annotations.Creatable;
import org.eclipse.e4.ui.di.UISynchronize;

import jakarta.inject.Inject;
import eclipsectlmcp.mcp.ToolExecution;

/**
 * Runs tool code on the Eclipse UI thread, carrying the {@link ToolExecution} status across.
 * <p>
 * Synchronous calls keep going through {@link UISynchronize#syncExec}: the workbench synchronizer lets the UI
 * thread run them even while it waits for a scheduling rule held by the calling thread, which avoids deadlocks
 * with workspace operations. UI work of a cancelled tool invocation (its MCP time limit elapsed) is skipped if it
 * has not started yet; synchronous callers then get an {@link OperationCanceledException}.
 */
@Creatable
public class UISynchronizeCallable
{
	@Inject
	public UISynchronize uiSync;

    public void syncExec(Runnable runnable)
    {
        ToolExecution.checkCancelled();
        AtomicBoolean skipped = new AtomicBoolean();
		uiSync.syncExec(ToolExecution.propagate(() -> {
		    if (ToolExecution.isCancelled())
		        skipped.set(true);
		    else
		        runnable.run();
		}));
		if (skipped.get())
		    ToolExecution.checkCancelled();
	}

	public void asyncExec(Runnable runnable)
	{
		uiSync.asyncExec(ToolExecution.propagate(() -> {
		    if (!ToolExecution.isCancelled())
		        runnable.run();
		}));
	}

	public <T> Future<T> asyncCall(Callable<T> callable )
	{
        CompletableFuture<T> future = new CompletableFuture<>();
        uiSync.asyncExec(ToolExecution.propagate(() -> {
            try
            {
                ToolExecution.checkCancelled();
                T result = callable.call();
                future.complete(result);
            }
            catch (Exception e)
            {
                future.completeExceptionally(e);
            }
        }));
        return future;
	}

	/**
     * Executes a task in the UI thread synchronously.
     *
     * @param <T> The return type of the task
     * @param callable The task to execute
     * @return The result of the task
     * @throws OperationCanceledException when the tool invocation was cancelled before the task started
     */
    public <T> T syncCall(Callable<T> callable) {
        ToolExecution.checkCancelled();
        AtomicReference<T> result = new AtomicReference<T>();
        AtomicReference<Exception> exception = new AtomicReference<Exception>();
        AtomicBoolean skipped = new AtomicBoolean();

        uiSync.syncExec(ToolExecution.propagate(() -> {
            if (ToolExecution.isCancelled())
            {
                skipped.set(true);
                return;
            }
            try
            {
                result.set( callable.call() );
            }
            catch (Exception e)
            {
                exception.set(e);
            }
        }));
        if (skipped.get())
            ToolExecution.checkCancelled();
        if (Objects.nonNull(exception.get()))
        {
        	Exception e = exception.get();
            throw new RuntimeException(e.getMessage(), e);
        }
        T typedResult = result.get();
        return typedResult;
    }

}
