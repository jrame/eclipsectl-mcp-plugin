package eclipsectlmcp.mcp;

import java.lang.reflect.Method;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

import org.apache.commons.lang3.exception.ExceptionUtils;
import org.eclipse.core.runtime.ILog;
import org.eclipse.e4.core.di.annotations.Creatable;
import org.osgi.framework.Bundle;
import org.osgi.framework.FrameworkUtil;

import eclipsectlmcp.mcp.annotations.ToolParam;
import io.modelcontextprotocol.server.McpServer;
import io.modelcontextprotocol.server.McpServerFeatures;
import io.modelcontextprotocol.server.McpServerFeatures.SyncToolSpecification;
import io.modelcontextprotocol.server.McpSyncServer;
import io.modelcontextprotocol.server.McpSyncServerExchange;
import io.modelcontextprotocol.spec.McpSchema;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import io.modelcontextprotocol.spec.McpSchema.Tool;
import io.modelcontextprotocol.spec.McpServerTransportProvider;
import io.modelcontextprotocol.spec.McpStreamableServerTransportProvider;
import jakarta.inject.Inject;

@Creatable
public class McpServerFactory
{
    private static final String COMMON_INSTRUCTIONS = """
            These tools act on the workspace of a running Eclipse IDE, which the user may be using at the same time.
            - File paths are relative to a project ('src/com/example/Main.java', with projectName) or start with /projectName/. \
            Line numbers start at 1.
            - After changing files outside these tools, refresh them in Eclipse before building, testing or refactoring.
            - A write is refused when the file has unsaved editor changes or changed since it was read: read it again, do not force it.
            - A failed call explains what to correct; do not repeat it unchanged.""";

    @Inject
    private ILog logger;

    private final Duration progressInterval;

    public McpServerFactory()
    {
        this( ToolProgress.INTERVAL );
    }

    /** For tests: a shorter interval between progress notifications. */
    McpServerFactory( Duration progressInterval )
    {
        this.progressInterval = progressInterval;
    }
    
    private McpSchema.Implementation createImplementationInfo( Object serverImplementation )
    {
        var mcpServerAnnotation = serverImplementation.getClass().getAnnotation( eclipsectlmcp.mcp.annotations.McpServer.class );
        
        var serverName = mcpServerAnnotation.name();
        var version = getVersionNumber();
        McpSchema.Implementation info = McpSchema.Implementation.builder( serverName, version ).build(); 
        return info;
    }
    
    public String getVersionNumber()
    {
        return Optional.ofNullable( FrameworkUtil.getBundle(McpServerFactory.class) )
                        .map( Bundle::getVersion ).map( Object::toString )
                        .orElse( "1.0.0" );
    }
    
    
    /** The servers only provide tools, and their list never changes while they run. */
    private McpSchema.ServerCapabilities createCapabilities()
    {
        return McpSchema.ServerCapabilities.builder().tools( false ).build();
    }

    /** Text that clients give to the model when it connects: the purpose of the server, then the shared conventions. */
    static String instructions( Object serverImplementation )
    {
        String description = serverImplementation.getClass()
                .getAnnotation( eclipsectlmcp.mcp.annotations.McpServer.class ).description();
        return ( description.isBlank() ? "" : description + "\n\n" ) + COMMON_INSTRUCTIONS;
    }

    /**
     * Executes a tool call with the provided arguments, bounded by the configured default tool timeout.
     * 
     * @param executor The tool executor
     * @param tool The tool definition
     * @param args The arguments for the tool call
     * @return The result of the tool call
     */
    private CallToolResult executeCallTool( ToolExecutor executor, Tool tool, Map<String, Object> args )
    {
        return executeCallTool( executor, tool, args, ToolTimeoutPolicy.defaultTimeout() );
    }

    /**
     * Executes a tool call on the plugin tool thread pool. When the time limit elapses the worker is
     * interrupted and an MCP error result such as {@code Error: tool 'x' timed out after 600 s} is returned.
     */
    CallToolResult executeCallTool( ToolExecutor executor, Tool tool, Map<String, Object> args, Duration defaultTimeout )
    {
        try
        {
            var result = executor.execute( tool.name(), args, defaultTimeout );
            return createTextCallToolResult( result );
        }
        catch ( ToolTimeoutException e )
        {
            if (logger != null) logger.warn( e.getMessage() );
            return createErrorResult( "Error: " + e.getMessage() );
        }
        catch ( ToolArgumentException e )
        {
            // A client mistake, reported before the tool runs: readable text, no stack trace in the log.
            return createErrorResult( "Error: " + e.getMessage() );
        }
        catch ( InterruptedException e )
        {
            Thread.currentThread().interrupt();
            return createErrorResult( "Error: tool '" + tool.name() + "' was interrupted" );
        }
        catch ( Exception e )
        {
            if (logger != null) logger.error( e.getMessage(), e );
            return createErrorResult( e );
        }
    }
    
    
    /**
     * Creates a text-based tool call result from the provided object.
     * 
     * @param result The result object from tool execution
     * @return A CallToolResult containing the text representation of the result
     */
    private CallToolResult createTextCallToolResult( Object result )
    {
        ToolExecution.Result execution = result instanceof ToolExecution.Result explicit
                ? explicit : new ToolExecution.Result(result, false);
        // TODO: support other content types
        var content = new McpSchema.TextContent( 
                new McpSchema.Annotations( List.of( McpSchema.Role.ASSISTANT ), 0.0 ),
                Optional.ofNullable( execution.value() ).map( Object::toString ).orElse( "" ) );
        return McpSchema.CallToolResult.builder().addContent( content ).isError( execution.isError() ).build();
    }
    
    public CallToolResult createErrorResult( Exception e )
    {
        return createErrorResult( "Error: " + ExceptionUtils.getRootCauseMessage( e ) );
    }

    private CallToolResult createErrorResult( String message )
    {
        var content = new McpSchema.TextContent( message );
        return McpSchema.CallToolResult.builder().addContent( content ).isError( true ).build();
    }
    
    /**
     * Extracts tool definitions from methods annotated with
     * {@link eclipsectl.mcp.annotations.Tool}.
     * <p>
     * This method processes the annotations on methods and their parameters to
     * create MCP tool definitions that can be registered with an MCP server.
     * 
     * @param methods The methods to extract tool definitions from
     * @return List of tool definitions
     */
    private List<McpSchema.Tool> extractAnnotatedTools( Method ... methods )
    {
        var tools = new ArrayList<McpSchema.Tool>();
        
        for ( Method method : methods )
        {
            var toolAnnotation = method.getAnnotation( eclipsectlmcp.mcp.annotations.Tool.class );
            if ( toolAnnotation != null )
            {
                var properties = new LinkedHashMap<String, Object>();
                var required   = new ArrayList<String>();
                
                for ( var param : method.getParameters() )
                {
                    ToolParam toolParamAnnotation = param.getAnnotation( ToolParam.class );
                    if ( toolParamAnnotation != null )
                    {
                        String name = ToolExecutor.toParamName( param ); 
                        properties.put( name, propertySchema( toolParamAnnotation ) );
                        if ( toolParamAnnotation.required() )
                        {
                            required.add( name );
                        }
                    }
                }
                var schema = new LinkedHashMap<String, Object>();
                schema.put( "type", toolAnnotation.type() );
                schema.put( "properties", properties );
                schema.put( "required", required );
                schema.put( "additionalProperties", false );
                String title = toolAnnotation.title().isEmpty() ? toolAnnotation.name() : toolAnnotation.title();
                McpSchema.Tool tool = McpSchema.Tool.builder( toolAnnotation.name(), schema )
                                                    .title( title )
                                                    .description( toolAnnotation.description() )
                                                    .annotations( toolAnnotations( toolAnnotation, title ) )
                                                    .build();
                tools.add( tool );
            }
        }
        return tools;
    }

    /**
     * JSON schema of one parameter. A union such as {@code "string|array"} is advertised as
     * {@code "type": ["string", "array"]}; types that include {@code array} also advertise {@code items}.
     */
    static Map<String, Object> propertySchema( ToolParam parameter )
    {
        var property = new LinkedHashMap<String, Object>();
        List<String> types = ToolContract.schemaTypes( parameter.type() );
        property.put( "type", types.size() == 1 ? types.getFirst() : types );
        if ( types.contains( "array" ) )
        {
            property.put( "items", Map.of( "type", parameter.items() ) );
        }
        property.put( "description", parameter.description() );
        return property;
    }

    /**
     * MCP behaviour hints of a tool. Read-only tools are advertised as non-destructive and idempotent whatever
     * their other attributes, as the specification ignores those hints when {@code readOnlyHint} is true.
     */
    static McpSchema.ToolAnnotations toolAnnotations( eclipsectlmcp.mcp.annotations.Tool tool, String title )
    {
        boolean readOnly = tool.readOnly();
        return new McpSchema.ToolAnnotations( title,
                                              readOnly,
                                              !readOnly && tool.destructive(),
                                              readOnly || tool.idempotent(),
                                              tool.openWorld(),
                                              null ); // returnDirect: not part of the MCP specification
    }

    public McpSyncServer createSyncServer( Object serverImplementation, McpServerTransportProvider transportProvider )
    {
        requireMcpServerAnnotation( serverImplementation );
        return configure( McpServer.sync( transportProvider ), serverImplementation );
    }

    public McpSyncServer createSyncServer( Object serverImplementation, McpStreamableServerTransportProvider transportProvider )
    {
        requireMcpServerAnnotation( serverImplementation );
        return configure( McpServer.sync( transportProvider ), serverImplementation );
    }

    /** Shared configuration for single-session and streamable transports, which use distinct builders. */
    private McpSyncServer configure( McpServer.SyncSpecification<?> specification, Object serverImplementation )
    {
        return specification.serverInfo( createImplementationInfo( serverImplementation ) )
                            .capabilities( createCapabilities() )
                            .instructions( instructions( serverImplementation ) )
                            // ToolArgumentValidator checks the same schema with more helpful messages, and still
                            // accepts the numbers and booleans that older clients send as strings.
                            .validateToolInputs( false )
                            .tools( createToolSpecifications( serverImplementation ) )
                            .build();
    }

    private List<SyncToolSpecification> createToolSpecifications( Object serverImplementation )
    {
        var executor = new ToolExecutor( serverImplementation );
        var tools    = extractAnnotatedTools( executor.getFunctions() );
        if ( tools.isEmpty() && logger != null )
        {
            logger.warn( "No tools found in " + serverImplementation.getClass() );
        }
        // Builtin servers are kept consistent by ToolParameterContractTest; report any other mismatch.
        var violations = ToolContract.violations( executor );
        if ( !violations.isEmpty() && logger != null )
        {
            logger.warn( "Inconsistent tool parameter declarations in " + serverImplementation.getClass().getName()
                    + ":\n" + String.join( "\n", violations ) );
        }
        // map all tools to SyncToolSpecification
        var toolSpecifications = tools.stream().map( tool -> 
                    McpServerFeatures.SyncToolSpecification.builder()
                    .tool( tool )
                    .callHandler( (exchange, request) -> callWithProgress( executor, tool, exchange, request ) )
                    .build()
                ).collect( Collectors.toList() );
        
        return toolSpecifications;
    }

    /** Runs the tool, sending progress notifications if the client asked for them with a progress token. */
    private CallToolResult callWithProgress( ToolExecutor executor, Tool tool, McpSyncServerExchange exchange, McpSchema.CallToolRequest request )
    {
        Object token = request.progressToken();
        if ( token == null )
        {
            return executeCallTool( executor, tool, request.arguments() );
        }
        try ( var progress = ToolProgress.start( progressInterval, seconds -> exchange.progressNotification(
                McpSchema.ProgressNotification.builder( token, seconds.doubleValue() )
                                              .message( tool.name() + " is still running (" + seconds + " s)" ).build() ) ) )
        {
            return executeCallTool( executor, tool, request.arguments() );
        }
    }

    private void requireMcpServerAnnotation( Object serverImplementation )
    {
        Optional.ofNullable( serverImplementation.getClass().getAnnotation( eclipsectlmcp.mcp.annotations.McpServer.class ) )
                .orElseThrow( () -> new IllegalArgumentException( "Not an MCP server" ) );
    }
    
}
