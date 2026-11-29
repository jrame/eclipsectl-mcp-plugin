package eclipsectlmcp.tests.fixtures;

/** Compiled into a binary-only library by JavaSourceIntegrationTest. */
public class SourceLibraryFixture {
    public String value() {
        return "library-value";
    }

    public String value(int count) {
        return "int-value";
    }

    public String value(String text) {
        return "string-value";
    }

    public static class Nested {
        public int answer() {
            return 42;
        }
    }
}
