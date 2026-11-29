package eclipsectlmcp.mcp.services;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;

import org.eclipse.core.runtime.Platform;
import org.eclipse.jdt.core.IJavaElement;
import org.eclipse.jdt.core.IPackageFragmentRoot;
import org.eclipse.jdt.core.IType;
import org.eclipse.jface.preference.IPreferenceStore;
import org.osgi.framework.Bundle;

/** Reflective adapter: ECD remains optional and owns the engine preference. */
final class EnhancedClassDecompiler {
    private static final String PLUGIN = "org.sf.feeling.decompiler";

    private EnhancedClassDecompiler() { }

    static String decompile(IType type) throws Exception {
        Bundle bundle = Platform.getBundle(PLUGIN);
        if (bundle == null || bundle.getState() == Bundle.INSTALLED
                || bundle.getState() == Bundle.UNINSTALLED) {
            throw new IllegalStateException("Enhanced Class Decompiler is not installed or cannot be resolved.");
        }
        bundle.start(Bundle.START_TRANSIENT);
        Class<?> pluginClass = bundle.loadClass(PLUGIN + ".JavaDecompilerPlugin");
        Object plugin = pluginClass.getMethod("getDefault").invoke(null);
        IPreferenceStore preferences = (IPreferenceStore) pluginClass.getMethod("getPreferenceStore").invoke(plugin);
        String engine = preferences.getString("org.sf.feeling.decompiler.type");
        Object descriptor = pluginClass.getMethod("getDecompilerDescriptor", String.class).invoke(plugin, engine);
        Class<?> descriptorClass = bundle.loadClass(PLUGIN + ".editor.IDecompilerDescriptor");
        if (descriptor == null || !Boolean.TRUE.equals(descriptorClass.getMethod("isEnabled").invoke(descriptor))) {
            throw new IllegalStateException("The configured ECD engine '" + engine
                    + "' is unavailable. Check Preferences > Java > Decompiler.");
        }
        Object shared = descriptorClass.getMethod("getDecompiler").invoke(descriptor);
        // Descriptors cache mutable engines. A separate instance avoids interfering
        // with editors or concurrent MCP requests while a decompilation runs.
        Object decompiler = shared.getClass().getConstructor().newInstance();
        Class<?> api = bundle.loadClass(PLUGIN + ".editor.IDecompiler");
        decompile(type, api, decompiler);
        String source = (String) api.getMethod("getSource").invoke(decompiler);
        if (source == null || source.isBlank()) {
            throw new IllegalStateException("The configured ECD engine '" + engine + "' produced no source.");
        }
        return "// Decompiled by Enhanced Class Decompiler (" + engine + ")\n" + source;
    }

    private static void decompile(IType type, Class<?> api, Object decompiler) throws Exception {
        var root = (IPackageFragmentRoot) type.getAncestor(IJavaElement.PACKAGE_FRAGMENT_ROOT);
        var resource = root.getResource();
        var location = resource == null ? root.getPath() : resource.getLocation();
        String packagePath = type.getPackageFragment().getElementName().replace('.', '/');
        String classFile = type.getClassFile().getElementName();
        if (location != null && location.toFile().exists()) {
            if (root.isArchive() && location.toFile().isFile()) {
                api.getMethod("decompileFromArchive", String.class, String.class, String.class)
                        .invoke(decompiler, location.toOSString(), packagePath, classFile);
                return;
            }
            if (!root.isArchive() && location.toFile().isDirectory()) {
                api.getMethod("decompile", String.class, String.class, String.class)
                        .invoke(decompiler, location.toOSString(), packagePath, classFile);
                return;
            }
        }
        // JRT modules and virtual roots have no ordinary archive/directory path.
        // Copy the enclosing class family so engines can resolve inner classes.
        Path temporary = Files.createTempDirectory("eclipsectl-decompile-");
        try {
            Path folder = Files.createDirectories(temporary.resolve(packagePath));
            String outer = classFile.split("\\$", 2)[0].replaceFirst("\\.class$", "");
            for (var sibling : type.getPackageFragment().getClassFiles()) {
                String name = sibling.getElementName();
                if (name.equals(outer + ".class") || name.startsWith(outer + "$")) {
                    Files.write(folder.resolve(name), sibling.getBytes());
                }
            }
            api.getMethod("decompile", String.class, String.class, String.class)
                    .invoke(decompiler, temporary.toString(), packagePath, classFile);
        } finally {
            try (var paths = Files.walk(temporary)) {
                for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
            }
        }
    }
}
