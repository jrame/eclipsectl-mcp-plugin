package eclipsectlmcp.tests.mcp.transport;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.time.Duration;

import org.apache.catalina.startup.Tomcat;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import eclipsectlmcp.mcp.McpServerFactory;
import eclipsectlmcp.mcp.http.HttpMcpServletConfiguration;

/** Web pages of other origins must not reach the production transport, even with a valid token (DNS rebinding). */
@Timeout(20)
public class HttpMcpOriginTest
{
    private static final String INITIALIZE = """
            {"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-06-18",
             "capabilities":{},"clientInfo":{"name":"test","version":"1"}}}""";

    @Test
    public void onlyLocalPagesAndNonBrowserClientsAreAccepted() throws Exception
    {
        org.apache.catalina.webresources.TomcatURLStreamHandlerFactory.disable();
        var directory = Files.createTempDirectory("mcp-origin-test");
        var tomcat = new Tomcat();
        tomcat.setBaseDir(directory.toString());
        tomcat.setPort(0);
        tomcat.getConnector().setProperty("address", "127.0.0.1");
        var context = tomcat.addContext("", directory.toString());
        HttpMcpServletConfiguration.configureAuthentication(context, "secret");
        var transport = HttpMcpServletConfiguration.createTransport("typed");
        var server = new McpServerFactory().createSyncServer(new TypedToolHttpTest.TypedTools(), transport);
        HttpMcpServletConfiguration.addServlet(context, "typed", transport);
        try
        {
            tomcat.start();
            String url = "http://127.0.0.1:" + tomcat.getConnector().getLocalPort() + "/mcp/typed";
            for (String origin : new String[] {null, "http://localhost", "http://localhost:6274", "http://127.0.0.1:3000"})
                assertEquals(200, initialize(url, origin), "Origin: " + origin);
            for (String origin : new String[] {"https://attacker.example", "http://localhost.attacker.example",
                    "http://localhost:80.attacker.example", "null"})
                assertEquals(403, initialize(url, origin), "Origin: " + origin);
        }
        finally
        {
            server.close();
            tomcat.stop();
            tomcat.destroy();
            // This fresh temporary directory contains only this test's embedded Tomcat files.
            try (var paths = Files.walk(directory))
            {
                for (var path : paths.sorted(java.util.Comparator.reverseOrder()).toList()) Files.delete(path);
            }
        }
    }

    private static int initialize(String url, String origin) throws Exception
    {
        var request = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(5))
                .header("Authorization", "Bearer secret")
                .header("Content-Type", "application/json")
                .header("Accept", "application/json, text/event-stream")
                .POST(HttpRequest.BodyPublishers.ofString(INITIALIZE));
        if (origin != null) request.header("Origin", origin);
        try (var client = HttpClient.newHttpClient())
        {
            return client.send(request.build(), HttpResponse.BodyHandlers.ofString()).statusCode();
        }
    }
}
