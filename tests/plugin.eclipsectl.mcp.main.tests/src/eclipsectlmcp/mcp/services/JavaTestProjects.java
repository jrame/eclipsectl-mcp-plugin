package eclipsectlmcp.mcp.services;

import static org.junit.jupiter.api.Assertions.assertNotEquals;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.BooleanSupplier;

import org.eclipse.core.resources.IContainer;
import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IFolder;
import org.eclipse.core.resources.IMarker;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IProjectDescription;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.IncrementalProjectBuilder;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.IPath;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.debug.core.DebugPlugin;
import org.eclipse.debug.core.ILaunch;
import org.eclipse.debug.core.ILaunchConfiguration;
import org.eclipse.debug.core.ILaunchManager;
import org.eclipse.jdt.core.IClasspathEntry;
import org.eclipse.jdt.core.IJavaProject;
import org.eclipse.jdt.core.JavaCore;
import org.eclipse.jdt.launching.IJavaLaunchConfigurationConstants;
import org.eclipse.jdt.launching.JavaRuntime;

/** Disposable, built Java projects for test-tool tests, and the cleanup of their launches. */
final class JavaTestProjects {

    private final List<IProject> projects = new ArrayList<>();

    /**
     * Creates and builds a Java 21 project with the given comma-separated source folders, classpath
     * containers (e.g. the JUnit containers) and files, and checks that it compiles.
     */
    IJavaProject create(String sourceFolders, Map<String, String> files, IPath... containers) throws Exception {
        String name = "TestTools_" + UUID.randomUUID().toString().replace("-", "");
        IProject project = ResourcesPlugin.getWorkspace().getRoot().getProject(name);
        projects.add(project);
        project.create(null);
        project.open(null);
        IProjectDescription description = project.getDescription();
        description.setNatureIds(new String[] { JavaCore.NATURE_ID });
        project.setDescription(description, null);
        IJavaProject java = JavaCore.create(project);
        List<IClasspathEntry> entries = new ArrayList<>();
        for (String folder : sourceFolders.split(",")) {
            folders(project.getFolder(folder));
            entries.add(JavaCore.newSourceEntry(project.getFolder(folder).getFullPath()));
        }
        entries.add(JavaRuntime.getDefaultJREContainerEntry());
        for (IPath container : containers) {
            entries.add(JavaCore.newContainerEntry(container));
        }
        java.setRawClasspath(entries.toArray(IClasspathEntry[]::new), project.getFullPath().append("bin"), null);
        Map<String, String> options = java.getOptions(false);
        JavaCore.setComplianceOptions("21", options);
        java.setOptions(options);
        for (var file : files.entrySet()) {
            IFile target = project.getFile(file.getKey());
            folders(target.getParent());
            target.create(new ByteArrayInputStream(file.getValue().getBytes(StandardCharsets.UTF_8)), true, null);
        }
        project.build(IncrementalProjectBuilder.FULL_BUILD, null);
        for (IMarker marker : project.findMarkers(IMarker.PROBLEM, true, IResource.DEPTH_INFINITE)) {
            assertNotEquals(IMarker.SEVERITY_ERROR, marker.getAttribute(IMarker.SEVERITY, 0),
                    marker.getAttribute(IMarker.MESSAGE, ""));
        }
        return java;
    }

    boolean owns(String projectName) {
        return projects.stream().anyMatch(project -> project.getName().equals(projectName));
    }

    /** Terminates and removes the test-tool launches of the created projects, then deletes the projects. */
    void dispose() throws Exception {
        ILaunchManager manager = DebugPlugin.getDefault().getLaunchManager();
        for (ILaunch launch : manager.getLaunches()) {
            ILaunchConfiguration config = launch.getLaunchConfiguration();
            if (config == null) {
                // The temporary configuration of an ended test run is already deleted.
                if (launch.isTerminated()
                        && LaunchHistory.name(launch).startsWith(TemporaryLaunchConfigurations.NAME_PREFIX)) {
                    manager.removeLaunch(launch);
                }
                continue;
            }
            if (!config.getName().startsWith(TemporaryLaunchConfigurations.NAME_PREFIX)) {
                continue;
            }
            String projectName;
            try {
                projectName = config.getAttribute(IJavaLaunchConfigurationConstants.ATTR_PROJECT_NAME, "");
            } catch (CoreException e) {
                continue; // Deleted meanwhile: its launch has terminated.
            }
            if (owns(projectName)) {
                // The runner reports its results before its JVM releases the project directory on Windows.
                for (int i = 0; i < 50 && !launch.isTerminated(); i++) {
                    Thread.sleep(100);
                }
                if (launch.canTerminate()) {
                    launch.terminate();
                    for (int i = 0; i < 50 && !launch.isTerminated(); i++) {
                        Thread.sleep(100);
                    }
                }
                manager.removeLaunch(launch);
                delete(config::exists, config::delete);
            }
        }
        for (IProject project : projects.reversed()) {
            delete(project::exists, () -> project.delete(true, true, null));
        }
        projects.clear();
    }

    private interface Deletion {
        void run() throws CoreException;
    }

    /**
     * Windows can keep files locked for a moment after the JVM that used them has terminated, and the plugin deletes
     * its temporary configurations at the same time.
     */
    private static void delete(BooleanSupplier exists, Deletion deletion) throws Exception {
        for (int attempt = 1; exists.getAsBoolean(); attempt++) {
            try {
                deletion.run();
            } catch (CoreException e) {
                if (attempt == 50) {
                    throw e;
                }
                Thread.sleep(100);
            }
        }
    }

    private static void folders(IContainer container) throws Exception {
        if (container instanceof IFolder folder && !folder.exists()) {
            folders(folder.getParent());
            folder.create(true, true, null);
        }
    }
}
