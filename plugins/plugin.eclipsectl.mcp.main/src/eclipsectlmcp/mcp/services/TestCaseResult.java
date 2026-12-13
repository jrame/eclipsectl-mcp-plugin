package eclipsectlmcp.mcp.services;

/**
 * The final result of one executed test case (or of a failing test container), read from the test
 * framework's own model.
 */
record TestCaseResult(String className, String testName, Outcome outcome, String message, double seconds) {

    /** Outcome of a test; the labels are those of the Eclipse JUnit model. */
    enum Outcome {
        PASSED("OK"),
        FAILED("Failure"),
        ERROR("Error"),
        SKIPPED("Ignored"),
        NOT_RUN("Undefined");

        private final String label;

        Outcome(String label) {
            this.label = label;
        }

        String label() {
            return label;
        }

        boolean isFailure() {
            return this == FAILED || this == ERROR;
        }
    }

    TestCaseResult {
        message = message == null ? "" : message;
    }

    @Override
    public String toString() {
        StringBuilder sb = new StringBuilder();
        sb.append(className).append('#').append(testName).append(" [").append(outcome.label()).append("] - ")
                .append(seconds).append('s');
        if (!message.isEmpty()) {
            sb.append("\n  Message: ").append(message);
        }
        return sb.toString();
    }
}
