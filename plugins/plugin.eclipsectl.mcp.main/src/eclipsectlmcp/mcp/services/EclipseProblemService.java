package eclipsectlmcp.mcp.services;

import eclipsectlmcp.mcp.ToolExecution;
import eclipsectlmcp.tools.ResourceUtilities;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IMarker;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.IWorkspaceRoot;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.ILog;
import org.eclipse.e4.core.di.annotations.Creatable;

import jakarta.inject.Inject;

/** Reads the problems (errors, warnings, infos and tasks) that Eclipse reports as markers. */
@Creatable
public class EclipseProblemService {

    static final int DEFAULT_RESULTS = 50;
    static final int MAX_RESULTS = 500;

    @Inject
    private ILog logger;

    /** Each type is read with its subtypes, so a marker can match several of them. */
    private static final String[] MARKER_TYPES = {
        IMarker.PROBLEM,
        IMarker.TASK,
        "org.eclipse.ui.texteditor.spelling"
    };

    /**
     * Lists the problems of a file or folder, of a project, or of every open project, errors first.
     *
     * @param projectName Project to read, or the project containing filePath; blank for every open project
     * @param filePath File or folder to read; blank for the whole project or workspace
     * @param severity "error" (default), "warning", "info" (with the tasks) or "all"
     * @param maxResults Maximum number of problems to list (default 50, at most 500)
     * @param skipUnknownLocation If true, leaves out the problems without a line number
     * @return The counts of the whole scope, then the matching problems
     */
    public String getProblems(String projectName, String filePath, String severity, Integer maxResults,
            boolean skipUnknownLocation) {
        String wanted = severity == null || severity.isBlank() ? "error" : severity.strip().toLowerCase(Locale.ROOT);
        if (!List.of("error", "warning", "info", "all").contains(wanted)) {
            return ToolExecution.error("Error: Unknown severity '" + severity.strip() + "'. Use 'error', 'warning', 'info' or 'all'.");
        }
        int limit = maxResults == null || maxResults < 1 ? DEFAULT_RESULTS : Math.min(maxResults, MAX_RESULTS);
        try {
            IProject project = null;
            if (projectName != null && !projectName.isBlank()) {
                project = ResourcesPlugin.getWorkspace().getRoot().getProject(projectName.strip());
                if (!project.exists()) {
                    return ToolExecution.error("Error: Project '" + projectName.strip() + "' not found.");
                }
                if (!project.isOpen()) {
                    return ToolExecution.error("Error: Project '" + projectName.strip() + "' is closed.");
                }
            }
            IResource scope = project != null ? project : ResourcesPlugin.getWorkspace().getRoot();
            if (filePath != null && !filePath.isBlank()) {
                scope = findFile(project, filePath.strip());
                if (scope == null) {
                    return ToolExecution.error("Error: File not found" + (project == null ? "" : " in project '" + project.getName() + "'")
                            + ": " + filePath);
                }
            }

            Set<IMarker> markers = new LinkedHashSet<>();
            for (String type : MARKER_TYPES) {
                markers.addAll(Arrays.asList(scope.findMarkers(type, true, IResource.DEPTH_INFINITE)));
            }
            int[] counts = new int[3];
            List<Problem> problems = new ArrayList<>();
            for (IMarker marker : markers) {
                Problem problem = Problem.of(marker);
                if (problem == null) {
                    continue; // Deleted by a build since it was listed.
                }
                counts[problem.severity()]++;
                if ((wanted.equals("all") || wanted.equals(problem.severityName().toLowerCase(Locale.ROOT)))
                        && !(skipUnknownLocation && problem.line() < 1)) {
                    problems.add(problem);
                }
            }
            problems.sort(Comparator.comparingInt(Problem::severity).reversed()
                    .thenComparing(Problem::path).thenComparingInt(Problem::line));

            String where = scope.getType() == IResource.ROOT ? "all open projects" : scope.getFullPath().toString();
            StringBuilder result = new StringBuilder("Problems in ").append(where).append(": ")
                    .append(counts[IMarker.SEVERITY_ERROR]).append(" errors, ")
                    .append(counts[IMarker.SEVERITY_WARNING]).append(" warnings, ")
                    .append(counts[IMarker.SEVERITY_INFO]).append(" infos and tasks\n");
            if (problems.isEmpty()) {
                return result.append("No problem matches severity '").append(wanted).append("'.").toString();
            }
            if (problems.size() > limit) {
                result.append("Showing ").append(limit).append(" of ").append(problems.size())
                        .append(" with severity '").append(wanted).append("'\n");
            }
            result.append('\n');
            Map<IResource, List<String>> sources = new HashMap<>();
            for (Problem problem : problems.subList(0, Math.min(limit, problems.size()))) {
                result.append(problem).append('\n');
                String source = sourceLine(problem, sources);
                if (!source.isEmpty()) {
                    result.append("    > ").append(source).append('\n');
                }
            }
            return result.toString();
        } catch (CoreException e) {
            logger.error("Error retrieving Eclipse problems", e);
            return ToolExecution.error("Error retrieving problems: " + e.getMessage());
        }
    }

    /** The source line of a problem as saved on disk, or an empty string when it cannot be read. */
    private String sourceLine(Problem problem, Map<IResource, List<String>> sources) {
        if (problem.line() < 1 || !(problem.resource() instanceof IFile file)) {
            return "";
        }
        List<String> lines = sources.computeIfAbsent(file, key -> {
            try {
                return file.readString().lines().toList();
            } catch (CoreException e) {
                return List.of();
            }
        });
        return problem.line() <= lines.size() ? lines.get(problem.line() - 1).strip() : "";
    }

    /** The file or folder, only looked up in {@code project} unless it is {@code null}. */
    private IResource findFile(IProject project, String filePath) {
        IFile resolved = ResourceUtilities.findFile(project == null ? null : project.getName(), filePath);
        if (resolved != null && (project == null || project.equals(resolved.getProject()))) {
            return resolved; // Relative, /projectName/ and native absolute paths.
        }
        IWorkspaceRoot root = ResourcesPlugin.getWorkspace().getRoot();
        IResource member = filePath.startsWith("/") ? root.findMember(filePath) : null;
        if (member != null && (project == null || project.equals(member.getProject())) && member.isAccessible()) {
            return member; // A folder given as /projectName/path.
        }
        for (IProject candidate : project == null ? root.getProjects() : new IProject[] { project }) {
            if (!candidate.isOpen()) continue;

            IResource file = candidate.findMember(filePath);
            if (file != null && file.exists() && candidate.equals(file.getProject())) { // "../Other" leaves the project.
                return file;
            }
        }
        return null;
    }

    /** One marker, read once so that a concurrent build cannot change it while it is sorted and printed. */
    private record Problem(int severity, IResource resource, int line, String message, String type) {

        static Problem of(IMarker marker) {
            try {
                int severity = marker.getAttribute(IMarker.SEVERITY, IMarker.SEVERITY_INFO);
                return new Problem(Math.max(IMarker.SEVERITY_INFO, Math.min(IMarker.SEVERITY_ERROR, severity)),
                        marker.getResource(), marker.getAttribute(IMarker.LINE_NUMBER, -1),
                        marker.getAttribute(IMarker.MESSAGE, "No message provided"), describe(marker.getType()));
            } catch (CoreException e) {
                return null;
            }
        }

        String path() {
            return resource.getFullPath().toString();
        }

        String severityName() {
            return switch (severity) {
                case IMarker.SEVERITY_ERROR -> "ERROR";
                case IMarker.SEVERITY_WARNING -> "WARNING";
                default -> "INFO";
            };
        }

        @Override
        public String toString() {
            return severityName() + " " + path() + (line > 0 ? ":" + line : "") + " - " + message + " [" + type + "]";
        }

        private static String describe(String markerType) {
            return switch (markerType) {
                case "org.eclipse.jdt.core.problem" -> "Java";
                case "org.eclipse.jdt.core.buildpath_problem" -> "Java build path";
                case "org.eclipse.jdt.core.task", IMarker.TASK -> "Task";
                case "org.eclipse.m2e.core.maven2Problem" -> "Maven";
                case "org.eclipse.ui.texteditor.spelling" -> "Spelling";
                default -> markerType;
            };
        }
    }
}
