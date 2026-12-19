package eclipsectlmcp.mcp;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Parameter;
import java.time.Duration;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Predicate;

import eclipsectlmcp.mcp.annotations.Tool;
import eclipsectlmcp.mcp.annotations.ToolParam;

public class ToolExecutor
{
    Object functions;

    /** Tool name to method, resolved once; declaration order is preserved for tool listings. */
    private final Map<String, Method> toolsByName;

    public ToolExecutor( Object functions )
    {
        this.functions = functions;
        this.toolsByName = Collections.unmodifiableMap( scanTools( functions ) );
    }

    private static Map<String, Method> scanTools( Object functions )
    {
        var tools = new LinkedHashMap<String, Method>();
        Arrays.stream( functions.getClass().getDeclaredMethods() )
              .filter( method -> Objects.nonNull( method.getAnnotation( Tool.class ) ) )
              .forEach( method -> tools.putIfAbsent( toFunctionName( method ), method ) );
        return tools;
    }

    /**
     * Retrieves an array of {@link Method}s that are declared as a function_call
     * callback with the {@link Tool} annotation.
     *
     * @return
     */
    public Method[] getFunctions()
    {
        return toolsByName.values().toArray( Method[]::new );
    }

    /**
     * Submits a tool invocation to the plugin-owned {@link ToolThreadPool}. The returned future
     * supports {@code cancel(true)}, which interrupts the worker thread and cancels the invocation: UI-thread
     * work it has not started yet is skipped and its {@link ToolExecution#monitor() progress monitors} report
     * cancellation, so Eclipse operations stop instead of running on after the MCP call has returned.
     */
    public Future<Object> call( String name, Map<String, Object> args )
    {
        Method method = getFunctionCallbackByName( name ).orElseThrow( () -> new RuntimeException("Tool " + name + " not found!" ) );
        Object[] argValues = mapArguments( method, args == null ? Map.of() : args );
        ToolExecution.Cancellation cancellation = new ToolExecution.Cancellation();
        Callable<Object> task = () -> ToolExecution.capture( cancellation, () -> invokeMethod( method, argValues ) );
        return new InvocationFuture( ToolThreadPool.get().submit( task ), cancellation );
    }

    /** Future of one invocation; cancelling it also cancels the invocation's {@link ToolExecution.Cancellation}. */
    private record InvocationFuture( Future<Object> delegate, ToolExecution.Cancellation cancellation ) implements Future<Object>
    {
        @Override
        public boolean cancel( boolean mayInterruptIfRunning )
        {
            cancellation.cancel();
            return delegate.cancel( mayInterruptIfRunning );
        }

        @Override
        public boolean isCancelled()
        {
            return delegate.isCancelled();
        }

        @Override
        public boolean isDone()
        {
            return delegate.isDone();
        }

        @Override
        public Object get() throws InterruptedException, ExecutionException
        {
            return delegate.get();
        }

        @Override
        public Object get( long timeout, TimeUnit unit ) throws InterruptedException, ExecutionException, TimeoutException
        {
            return delegate.get( timeout, unit );
        }
    }

    /**
     * Runs a tool and waits for its {@link ToolExecution.Result}, cancelling it once the limit computed by
     * {@link ToolTimeoutPolicy#effectiveTimeout} elapses.
     *
     * @param defaultTimeout global limit; {@link Duration#ZERO} waits without limit
     * @throws ToolTimeoutException when the tool did not finish in time (the worker was interrupted)
     * @throws Exception the failure raised by the tool or by argument mapping
     */
    public Object execute( String name, Map<String, Object> args, Duration defaultTimeout ) throws Exception
    {
        Map<String, Object> arguments = args == null ? Map.of() : args;
        Method method = getFunctionCallbackByName( name ).orElseThrow( () -> new RuntimeException("Tool " + name + " not found!" ) );
        Duration timeout = ToolTimeoutPolicy.effectiveTimeout( method, arguments, defaultTimeout );
        Future<Object> future = call( name, arguments );
        try
        {
            return timeout.isZero() ? future.get() : future.get( timeout.toMillis(), TimeUnit.MILLISECONDS );
        }
        catch ( TimeoutException e )
        {
            future.cancel( true );
            throw new ToolTimeoutException( name, timeout );
        }
        catch ( InterruptedException e )
        {
            future.cancel( true );
            Thread.currentThread().interrupt();
            throw e;
        }
        catch ( ExecutionException e )
        {
            throw e.getCause() instanceof Exception cause ? cause : e;
        }
    }

    private Object invokeMethod( Method method, Object[] args )
    {
        try
        {
            return method.invoke( functions, args );
        }
        catch ( IllegalAccessException | IllegalArgumentException | InvocationTargetException e )
        {
            throw new RuntimeException( e );
        }
        
    }
    
    public Future<Object> call( String name, String[] args )
    {
        return call( name, toMap(args) );
    }
    
    /**
     * Validates {@code argMap} against the advertised schema of {@code method} and creates the array of
     * parameter values in declaration order.
     *
     * @throws ToolArgumentException for unknown, missing or mistyped arguments (see {@link ToolArgumentValidator})
     */
    public Object[] mapArguments( Method method, Map<String, Object> argMap )
    {
        return ToolArgumentValidator.map( toFunctionName( method ), method, argMap );
    }

    /**
     * Converts a String array of key-value pairs into a Map.
     * 
     * @param keyVal the String array of key-value pairs
     * @return the Map representation of the key-value pairs
     * @throws IllegalArgumentException if the input array is not a key-value array
     */
    public Map<String, Object> toMap( String[] keyVal )
    {
        if ( keyVal.length % 2 != 0 )
        {
            throw new IllegalArgumentException("Not a key-val array");
        }
        var map = new HashMap<String, Object>();
        for (int i = 0; i < keyVal.length; i += 2) 
        {
            map.put(keyVal[i], keyVal[i + 1]);
        }
        return map;
    }

    /**
     * Retrieves the function callback method with the specified name.
     *
     * @param name the name of the function
     * @return an Optional containing the function callback method, or an empty Optional if the function is not found
     */
    public Optional<Method> getFunctionCallbackByName( String name )
    {
        return Optional.ofNullable( toolsByName.get( name ) );
    }
    /**
     * Converts a Parameter object to its corresponding parameter name.
     *
     * @param parameter the Parameter object
     * @return the parameter name, or the annotated name if present, or the default name if no annotation is found
     */
    public static String toParamName( Parameter parameter )
    {
        return Optional.ofNullable( parameter.getAnnotation( eclipsectlmcp.mcp.annotations.ToolParam.class ) )
                    .map( ToolParam::name )
                    .filter( Predicate.not( String::isBlank ) )
                    .orElse( parameter.getName() );
    }
    /**
     * Retrieves the name of the function based on the provided Method object.
     *
     * @param method the Method object representing the function
     * @return the name of the function, or the annotated name if present, or the default name if no annotation is found
     */
    public static String toFunctionName( Method method )
    {
        return Optional.ofNullable( method.getAnnotation( eclipsectlmcp.mcp.annotations.Tool.class ) )
                .map( Tool::name )
                .filter( Predicate.not(String::isBlank))
                .orElse( method.getName() );
    }
    
}
