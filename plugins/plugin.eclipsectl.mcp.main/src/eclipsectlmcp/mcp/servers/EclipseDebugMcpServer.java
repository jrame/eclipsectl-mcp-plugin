package eclipsectlmcp.mcp.servers;

import java.util.List;
import java.util.Map;

import jakarta.inject.Inject;

import org.eclipse.e4.core.di.annotations.Creatable;

import eclipsectlmcp.mcp.annotations.McpServer;
import eclipsectlmcp.mcp.annotations.Tool;
import eclipsectlmcp.mcp.annotations.ToolParam;
import eclipsectlmcp.mcp.services.BreakpointManagementService;
import eclipsectlmcp.mcp.services.DebugSessionControlService;
import eclipsectlmcp.mcp.services.DebugInspectionService;
import eclipsectlmcp.mcp.services.DebugContextService;
import eclipsectlmcp.mcp.services.LaunchConfigurationService;
import eclipsectlmcp.mcp.services.LaunchExecutionService;

/**
 * MCP server providing Eclipse debugging capabilities.
 * Exposes tools for breakpoint management, launch configuration management,
 * debug session control, and runtime inspection.
 */
@Creatable
@McpServer(
	name = "eclipse-debug",
	version = "1.0.0",
	description = "Eclipse debugging tools for breakpoint management, debug session control, and runtime inspection"
)
public class EclipseDebugMcpServer {

	@Inject
	private BreakpointManagementService breakpointService;

	@Inject
	private DebugSessionControlService sessionControlService;

	@Inject
	private DebugInspectionService inspectionService;

	@Inject
	private DebugContextService contextService;

	@Inject
	private LaunchConfigurationService launchConfigurationService;

	@Inject
	private LaunchExecutionService launchExecutionService;

	// ========== Breakpoint Management ==========

	@Tool(
		name = "addBreakpoint",
		description = "Add a line breakpoint to a Java file with optional condition and hit count",
		destructive = false
	)
	public String addBreakpoint(
			@ToolParam(name = "filePath", description = "Path to the file (relative to the project, or absolute starting with /projectName/)", required = true) String filePath,
			@ToolParam(name = "lineNumber", description = "Line number (1-based)", required = true, type="integer") int lineNumber,
			@ToolParam(name = "projectName", description = "Optional project name for path resolution", required=false) String projectName,
			@ToolParam(name = "condition", description = "Optional breakpoint condition expression (e.g., 'userId == null')", required=false) String condition,
			@ToolParam(name = "hitCount", description = "Optional hit count (breakpoint triggers after N hits)", type="integer", required=false) Integer hitCount) {
		return breakpointService.addBreakpoint(filePath, lineNumber, projectName, condition, hitCount);
	}

	@Tool(
		name = "removeBreakpoint",
		description = "Remove a breakpoint from a Java file",
		idempotent = true
	)
	public String removeBreakpoint(
			@ToolParam(name = "filePath", description = "Path to the file (relative to the project, or absolute starting with /projectName/)", required = true) String filePath,
			@ToolParam(name = "lineNumber", description = "Line number (1-based)", required = true, type="integer") int lineNumber,
			@ToolParam(name = "projectName", description = "Optional project name", required=false) String projectName) {
		return breakpointService.removeBreakpoint(filePath, lineNumber, projectName);
	}

	@Tool(
		name = "listBreakpoints",
		description = "List all breakpoints in the workspace with their status, conditions, and locations",
		readOnly = true
	)
	public String listBreakpoints() {
		return breakpointService.listBreakpoints();
	}

	@Tool(
		name = "enableBreakpoint",
		description = "Enable a previously disabled breakpoint",
		destructive = false,
		idempotent = true
	)
	public String enableBreakpoint(
			@ToolParam(name = "filePath", description = "Path to the file (relative to the project, or absolute starting with /projectName/)", required = true) String filePath,
			@ToolParam(name = "lineNumber", description = "Line number (1-based)", required = true, type="integer") int lineNumber,
			@ToolParam(name = "projectName", description = "Optional project name", required=false) String projectName) {
		return breakpointService.enableBreakpoint(filePath, lineNumber, projectName);
	}

	@Tool(
		name = "disableBreakpoint",
		description = "Disable a breakpoint without removing it (keeps condition and hit count)",
		destructive = false,
		idempotent = true
	)
	public String disableBreakpoint(
			@ToolParam(name = "filePath", description = "Path to the file (relative to the project, or absolute starting with /projectName/)", required = true) String filePath,
			@ToolParam(name = "lineNumber", description = "Line number (1-based)", required = true, type="integer") int lineNumber,
			@ToolParam(name = "projectName", description = "Optional project name", required=false) String projectName) {
		return breakpointService.disableBreakpoint(filePath, lineNumber, projectName);
	}

	// ========== Thread Management ==========

	@Tool(
		name = "listThreads",
		description = "List all threads in the debug session with their state (running/suspended/stepping), current location if suspended, and which thread is focused",
		readOnly = true
	)
	public String listThreads(
			@ToolParam(name = "sessionName", description = "Optional debug session name (uses focused or first active session if omitted)", required=false) String sessionName) {
		return contextService.listThreads(sessionName);
	}

	@Tool(
		name = "selectThread",
		description = "Focus a thread by name for subsequent debug commands (step, getVariables, etc.). Pass empty threadName to reset to auto-select mode.",
		destructive = false,
		idempotent = true
	)
	public String selectThread(
			@ToolParam(name = "threadName", description = "Name of the thread to focus (e.g., 'main'). Empty to reset focus.", required = true) String threadName,
			@ToolParam(name = "sessionName", description = "Optional debug session name", required=false) String sessionName) {
		return contextService.selectThread(threadName, sessionName);
	}

	@Tool(
		name = "listProcesses",
		description = "List all active processes (run, debug, coverage modes) with their status, configuration names, and launch IDs",
		readOnly = true
	)
	public String listProcesses() {
		return contextService.listProcesses();
	}

	@Tool(name = "listLaunches", description = "List recent active and terminated executions, newest first, with their launch IDs, modes, and states.", readOnly = true)
	public String listLaunches(
			@ToolParam(name = "limit", description = "Maximum number of launches to show. Default: 20.", required = false, type = "integer") Integer limit) {
		return launchExecutionService.listLaunches(limit);
	}

	@Tool(name = "getLaunchStatus", description = "Get the state, processes, exit codes, log path, and available test counts for an exact launch ID.", readOnly = true)
	public String getLaunchStatus(
			@ToolParam(name = "launchId", description = "Launch ID returned by a launch tool, listLaunches, or listProcesses.", required = true) String launchId) {
		return launchExecutionService.getLaunchStatus(launchId);
	}

	@Tool(name = "getLaunchConsoleOutput", description = "Get recent process console output for an exact launch ID. Uses the launch log if Eclipse has removed the consoles and a log is available.", readOnly = true)
	public String getLaunchConsoleOutput(
			@ToolParam(name = "launchId", description = "Launch ID returned by a launch tool, listLaunches, or listProcesses.", required = true) String launchId,
			@ToolParam(name = "maxLines", description = "Maximum recent lines per console or log. Default: 100.", required = false, type = "integer") Integer maxLines) {
		return launchExecutionService.getLaunchConsoleOutput(launchId, maxLines);
	}

	// ========== Debug Session Control ==========

	@Tool(
		name = "runDebug",
		description = "Launch a debug configuration by name. Async by default with file logging. Use listRunConfigurations to see available configurations. "
				+ "An unknown configuration is reported as an error; with waitForCompletion, a process still running after 120 seconds is reported as an error (it keeps running).",
		destructive = false,
		openWorld = true
	)
	public String runDebug(
			@ToolParam(name = "configName", description = "Name of the debug configuration (case-insensitive)", required = true) String configName,
			@ToolParam(name = "waitForCompletion", description = "If true, waits for the process to terminate (max 120 seconds). Default: false", required = false, type = "boolean") Boolean waitForCompletion) {
		return sessionControlService.runDebug(configName, waitForCompletion != null && waitForCompletion);
	}

	@Tool(
		name = "listRunConfigurations",
		description = "List all available run configurations (launch configurations) in the workspace, including debug, run, and coverage modes",
		readOnly = true
	)
	public String listRunConfigurations() {
		return sessionControlService.listRunConfigurations();
	}

	@Tool(
		name = "createJavaLaunchConfiguration",
		description = "Create a local Java Application, JUnit 4, JUnit 5, or TestNG launch configuration. The type can be explicit or auto-detected from resolved test annotations/imports. Existing names are rejected by default.",
		destructive = false
	)
	public String createJavaLaunchConfiguration(
			@ToolParam(name = "mainClass", description = "Target Java class. For type='java' it must declare a main method; for test types it is the test class. Prefer a fully qualified name.", required = true) String mainClass,
			@ToolParam(name = "configName", description = "Configuration name. Defaults to the target class simple name.", required = false) String configName,
			@ToolParam(name = "projectName", description = "Optional Java project name. Inferred when the target class has exactly one workspace match.", required = false) String projectName,
			@ToolParam(name = "programArguments", description = "Optional program arguments exactly as they should appear on the command line.", required = false) String programArguments,
			@ToolParam(name = "vmArguments", description = "Optional JVM arguments exactly as they should appear on the command line.", required = false) String vmArguments,
			@ToolParam(name = "workingDirectory", description = "Optional absolute or workspace-relative working directory. Defaults to the project directory.", required = false) String workingDirectory,
			@ToolParam(name = "environmentVariables", description = "Optional object mapping environment variable names to string values.", required = false, type = "object") Map<String, String> environmentVariables,
			@ToolParam(name = "appendSystemEnvironment", description = "Whether configured variables are appended to the native environment. Default: true.", required = false, type = "boolean") Boolean appendSystemEnvironment,
			@ToolParam(name = "nameConflict", description = "Name collision policy: 'error' (default) or 'generate' to let Eclipse create a unique suffixed name.", required = false) String nameConflict,
			@ToolParam(name = "type", description = "Launch type: 'java' (default), 'junit4', 'junit5', 'testng', or 'auto'. Auto uses resolved annotations/imports and falls back to a main method.", required = false) String configurationType) {
		return launchConfigurationService.createJavaLaunchConfiguration(mainClass, configName, projectName,
				programArguments, vmArguments, workingDirectory, environmentVariables,
				appendSystemEnvironment, nameConflict, configurationType);
	}

	public String createJavaLaunchConfiguration(String mainClass, String configName, String projectName,
			String programArguments, String vmArguments, String workingDirectory,
			Map<String, String> environmentVariables, Boolean appendSystemEnvironment,
			String nameConflict) {
		return createJavaLaunchConfiguration(mainClass, configName, projectName, programArguments, vmArguments,
				workingDirectory, environmentVariables, appendSystemEnvironment, nameConflict, null);
	}

	@Tool(
		name = "getLaunchConfiguration",
		description = "Show the type, modes, Java launch attributes, working directory, and environment of a launch configuration. Environment values are hidden by default.",
		readOnly = true
	)
	public String getLaunchConfiguration(
			@ToolParam(name = "configName", description = "Exact launch configuration name", required = true) String configName,
			@ToolParam(name = "includeEnvironmentValues", description = "If true, includes environment values, which may expose secrets. Default: false.", required = false, type = "boolean") Boolean includeEnvironmentValues) {
		return launchConfigurationService.getLaunchConfiguration(configName, includeEnvironmentValues);
	}

	@Tool(
		name = "updateLaunchEnvironment",
		description = "Update environment variables for an existing launch configuration. Supports merging, full replacement, explicit removal, and native environment inheritance.",
		idempotent = true
	)
	public String updateLaunchEnvironment(
			@ToolParam(name = "configName", description = "Exact launch configuration name", required = true) String configName,
			@ToolParam(name = "variables", description = "Optional object mapping variable names to string values to merge or use as the complete replacement.", required = false, type = "object") Map<String, String> variables,
			@ToolParam(name = "removeVariables", description = "Optional array of variable names to remove in merge mode.", required = false, type = "array") List<String> removeVariables,
			@ToolParam(name = "updateMode", description = "Environment update mode: 'merge' (default) or 'replace'.", required = false) String updateMode,
			@ToolParam(name = "appendSystemEnvironment", description = "Optional native environment inheritance setting. Omit to keep the current value.", required = false, type = "boolean") Boolean appendSystemEnvironment) {
		return launchConfigurationService.updateLaunchEnvironment(configName, variables, removeVariables,
				updateMode, appendSystemEnvironment);
	}

	@Tool(
		name = "stepInto",
		description = "Step into the next method call (F5). Requires suspended debug session.",
		destructive = false,
		openWorld = true
	)
	public String stepInto() {
		return sessionControlService.stepInto();
	}

	@Tool(
		name = "stepOver",
		description = "Step over the current line (F6). Requires suspended debug session.",
		destructive = false,
		openWorld = true
	)
	public String stepOver() {
		return sessionControlService.stepOver();
	}

	@Tool(
		name = "stepReturn",
		description = "Step out of the current method (F7). Requires suspended debug session.",
		destructive = false,
		openWorld = true
	)
	public String stepReturn() {
		return sessionControlService.stepReturn();
	}

	@Tool(
		name = "resume",
		description = "Resume execution until next breakpoint or program termination (F8)",
		destructive = false,
		openWorld = true
	)
	public String resume() {
		return sessionControlService.resume();
	}

	@Tool(
		name = "suspend",
		description = "Suspend the current debug session to inspect state",
		destructive = false,
		idempotent = true
	)
	public String suspend() {
		return sessionControlService.suspend();
	}

	@Tool(
		name = "terminate",
		description = "Terminate the current debug session and stop the running program"
	)
	public String terminate() {
		return sessionControlService.terminate();
	}

	// ========== Runtime Inspection ==========

	@Tool(
		name = "getStackTrace",
		description = "Get the current stack trace with smart filtering to avoid overwhelming framework dumps",
		readOnly = true
	)
	public String getStackTrace(
			@ToolParam(name = "maxDepth", description = "Maximum number of frames to return (default 10)", type="integer", required=false) Integer maxDepth,
			@ToolParam(name = "packageFilter", description = "Only include frames from matching packages (e.g., 'com.example')", required=false) String packageFilter,
			@ToolParam(name = "skipFramework", description = "Skip framework packages like java.*, javax.*, org.eclipse.* (default true)", type="boolean", required=false) Boolean skipFramework) {
		return inspectionService.getStackTrace(maxDepth, packageFilter, skipFramework);
	}

	@Tool(
		name = "getVariables",
		description = "Get local variables from a stack frame with their names, types, and values",
		readOnly = true
	)
	public String getVariables(
			@ToolParam(name = "stackFrameIndex", description = "Index of the stack frame (0 = top, default 0)", type="integer", required=false) Integer stackFrameIndex) {
		return inspectionService.getVariables(stackFrameIndex);
	}

	@Tool(
		name = "evaluateExpression",
		description = "Evaluate a Java expression in a stack frame of the suspended debug session with the Eclipse JDT evaluation engine (waits up to 30 seconds) and return its value and type. "
				+ "The expression runs in the debugged program and may change its state (e.g. a method call). Compilation and evaluation failures are reported as errors.",
		openWorld = true
	)
	public String evaluateExpression(
			@ToolParam(name = "expression", description = "Java expression to evaluate in the frame context (e.g. 'args.length', 'list.size() > 2')", required = true) String expression,
			@ToolParam(name = "stackFrameIndex", description = "Index of the stack frame (0 = top, default 0)", type="integer", required=false) Integer stackFrameIndex) {
		return inspectionService.evaluateExpression(expression, stackFrameIndex);
	}

	@Tool(
		name = "getDebugStatus",
		description = "Get the current debug session status including state, location, thread count, and breakpoint count",
		readOnly = true
	)
	public String getDebugStatus() {
		return contextService.getDebugStatus();
	}
}
