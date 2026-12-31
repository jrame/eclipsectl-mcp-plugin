package eclipsectlmcp.mcp.http;

import java.time.Duration;
import java.util.List;

import org.apache.catalina.Context;
import org.apache.tomcat.util.descriptor.web.FilterDef;
import org.apache.tomcat.util.descriptor.web.FilterMap;

import io.modelcontextprotocol.json.jackson2.JacksonMcpJsonMapperSupplier;
import io.modelcontextprotocol.server.transport.DefaultServerTransportSecurityValidator;
import io.modelcontextprotocol.server.transport.HttpServletStreamableServerTransportProvider;
import jakarta.servlet.Servlet;

/** Shared production servlet configuration, also used by transport integration tests. */
public final class HttpMcpServletConfiguration
{
    /** Pages served by this computer, on any port. Requests without an Origin header (every non-browser client) pass. */
    private static final List<String> LOCAL_ORIGINS = List.of(
            "http://localhost:*", "https://localhost:*", "http://127.0.0.1:*", "https://127.0.0.1:*",
            "http://[::1]:*", "https://[::1]:*");

    /** The SDK closes idle sessions after 30 minutes by default, which would cut agents left open between two requests. */
    private static final Duration IDLE_SESSION_SWEEP = Duration.ofHours(24);

    private HttpMcpServletConfiguration() { }

    /**
     * Streamable HTTP transport of one server, at {@code /mcp/<serverName>}. As the MCP specification requires
     * against DNS rebinding, requests sent by a web page of another origin get HTTP 403.
     */
    public static HttpServletStreamableServerTransportProvider createTransport(String serverName)
    {
        return HttpServletStreamableServerTransportProvider.builder()
                .jsonMapper(new JacksonMcpJsonMapperSupplier().get())
                .mcpEndpoint("/mcp/" + serverName)
                .httpHeaderValidator(DefaultServerTransportSecurityValidator.builder().allowedOrigins(LOCAL_ORIGINS).build())
                .sessionSweepInterval(IDLE_SESSION_SWEEP)
                .build();
    }

    public static void configureAuthentication(Context context, String token)
    {
        var definition = new FilterDef();
        definition.setFilterName("mcpBearerAuthentication");
        definition.setFilter(new BearerTokenAuthenticationFilter(token));
        definition.setAsyncSupported("true");
        context.addFilterDef(definition);

        var mapping = new FilterMap();
        mapping.setFilterName(definition.getFilterName());
        mapping.addURLPattern("/mcp/*");
        context.addFilterMapBefore(mapping);
    }

    public static void addServlet(Context context, String serverName, Servlet servlet)
    {
        var wrapper = context.createWrapper();
        wrapper.setName("mcpServlet_" + serverName);
        wrapper.setServlet(servlet);
        wrapper.setLoadOnStartup(1);
        wrapper.setAsyncSupported(true);
        context.addChild(wrapper);
        context.addServletMappingDecoded("/mcp/" + serverName + "/*", wrapper.getName());
    }
}
