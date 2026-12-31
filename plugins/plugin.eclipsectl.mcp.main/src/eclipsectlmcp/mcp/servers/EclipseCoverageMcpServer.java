package eclipsectlmcp.mcp.servers;

import jakarta.inject.Inject;

import org.eclipse.e4.core.di.annotations.Creatable;

import eclipsectlmcp.mcp.annotations.McpServer;
import eclipsectlmcp.mcp.annotations.Tool;
import eclipsectlmcp.mcp.annotations.ToolParam;
import eclipsectlmcp.mcp.services.CoverageService;

/**
 * MCP server providing Eclipse code coverage capabilities via EclEmma.
 * Exposes 3 tools for running tests with coverage and analyzing coverage reports.
 *
 * Requires EclEmma (Eclipse Code Coverage) plugin to be installed.
 */
@Creatable
@McpServer(
	name = "eclipse-coverage",
	version = "1.0.0",
	description = "Test coverage with EclEmma, which must be installed in Eclipse: run tests with coverage, then read the results by project or class."
)
public class EclipseCoverageMcpServer {

	@Inject
	private CoverageService coverageService;

	@Tool(
		name = "runCoverage",
		description = "Launch a test configuration with EclEmma code coverage analysis enabled. Async by default with file logging. Requires EclEmma plugin to be installed. "
				+ "An unknown configuration is reported as an error; with waitForCompletion, a process still running after 120 seconds is reported as an error (it keeps running).",
		destructive = false,
		openWorld = true
	)
	public String runCoverage(
			@ToolParam(name = "configName", description = "Name of the launch configuration to run with coverage (case-insensitive)", required = true) String configName,
			@ToolParam(name = "waitForCompletion", description = "If true, waits for termination (max 120 seconds), then reports JUnit/TestNG test counts and exports the new JaCoCo .exec session to workspace .logs/eclipsectl (up to 15s for session availability). The output includes the absolute export path. Default: false", required = false, type = "boolean") Boolean waitForCompletion) {
		return coverageService.runCoverage(configName, waitForCompletion != null && waitForCompletion);
	}

	@Tool(
		name = "getCoverageReport",
		description = "Get overall coverage report for the last coverage session. Shows which code has been executed during tests.",
		readOnly = true
	)
	public String getCoverageReport() {
		return coverageService.getCoverageReport();
	}

	@Tool(
		name = "getClassCoverage",
		description = "Get detailed coverage information for a specific class, including line-by-line coverage and branch coverage. Returns annotated source with covered/uncovered lines.",
		readOnly = true
	)
	public String getClassCoverage(
			@ToolParam(name = "className", description = "Class name: fully qualified (e.g., 'com.example.Calculator'), simple name (e.g., 'Calculator'), or filename (e.g., 'Calculator.java')", required = true) String className) {
		return coverageService.getClassCoverage(className);
	}
}
