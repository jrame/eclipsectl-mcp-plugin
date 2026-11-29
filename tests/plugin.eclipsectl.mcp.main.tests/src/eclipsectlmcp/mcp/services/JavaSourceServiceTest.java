package eclipsectlmcp.mcp.services;

import static org.junit.jupiter.api.Assertions.*;

import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import org.eclipse.jdt.core.ICompilationUnit;
import org.eclipse.jdt.core.IJavaProject;
import org.eclipse.jdt.core.IOrdinaryClassFile;
import org.eclipse.jdt.core.IType;
import org.junit.jupiter.api.Test;

import eclipsectlmcp.mcp.ToolExecution;

public class JavaSourceServiceTest {
    @Test
    public void validatesBeforeAccessingWorkspace() throws Exception {
        for (String name : new String[] { null, "", "  " }) {
            var result = ToolExecution.capture(() -> new JavaSourceService().getSource(name, () -> {
                throw new AssertionError("Invalid names must not access the workspace");
            }));
            assertTrue(result.isError());
            assertTrue(result.value().toString().contains("class name"));
        }
    }

    @Test
    public void returnsEntireCompilationUnitAndTrimsName() {
        String source = "package sample; class Outer { class Inner {} }";
        var unit = stub(ICompilationUnit.class, Map.of("getSource", source));
        var type = stub(IType.class, Map.of("isBinary", false, "getCompilationUnit", unit));
        IJavaProject project = (IJavaProject) Proxy.newProxyInstance(IJavaProject.class.getClassLoader(),
                new Class<?>[] { IJavaProject.class }, (proxy, method, args) -> {
                    assertEquals("findType", method.getName());
                    assertEquals("sample.Outer.Inner", args[0]);
                    return type;
                });
        assertEquals(source, new JavaSourceService().getSource(" sample.Outer.Inner ", () -> List.of(project)));
    }

    @Test
    public void prefersOriginalSourceInLaterProjectOverDecompilation() {
        var calls = new AtomicInteger();
        var binary = binary(null);
        var attached = binary("original source");
        var service = new JavaSourceService() {
            @Override String decompile(IType type) {
                calls.incrementAndGet();
                return "decompiled";
            }
        };
        assertEquals("original source", service.getSource("sample.Library",
                () -> List.of(project(binary), project(attached))));
        assertEquals(0, calls.get());
    }

    @Test
    public void fallsBackForBinaryWithoutAttachedSource() {
        var binary = binary(null);
        var service = new JavaSourceService() {
            @Override String decompile(IType type) {
                assertSame(binary, type);
                return "// Decompiled\nclass Library {}";
            }
        };
        assertEquals("// Decompiled\nclass Library {}",
                service.getSource("sample.Library", () -> List.of(project(binary))));
    }

    @Test
    public void reportsOptionalAdapterFailureAsMcpError() throws Exception {
        var service = new JavaSourceService() {
            @Override String decompile(IType type) {
                throw new NoClassDefFoundError("incompatible ECD dependency");
            }
        };
        var result = ToolExecution.capture(() -> service.getSource("sample.Library",
                () -> List.of(project(binary(null)))));
        assertTrue(result.isError());
        assertTrue(result.value().toString().contains("Enhanced Class Decompiler: incompatible ECD dependency"));
    }

    @Test
    public void unknownClassHasFriendlyMessageWithoutCallingDecompiler() {
        assertEquals("Source is not available for sample.Missing",
                new JavaSourceService().getSource("sample.Missing", () -> List.of(project(null))));
    }

    private static IType binary(String source) {
        var file = stub(IOrdinaryClassFile.class, source == null ? Map.of() : Map.of("getSource", source));
        return stub(IType.class, Map.of("isBinary", true, "getClassFile", file));
    }

    private static IJavaProject project(IType type) {
        return stub(IJavaProject.class, type == null ? Map.of() : Map.of("findType", type));
    }

    private static <T> T stub(Class<T> api, Map<String, Object> values) {
        return api.cast(Proxy.newProxyInstance(api.getClassLoader(), new Class<?>[] { api },
                (proxy, method, args) -> switch (method.getName()) {
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    default -> values.get(method.getName());
                }));
    }
}
