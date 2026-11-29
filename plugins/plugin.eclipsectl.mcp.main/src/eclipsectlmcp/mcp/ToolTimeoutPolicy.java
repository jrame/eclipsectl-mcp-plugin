package eclipsectlmcp.mcp;

import java.lang.reflect.Method;
import java.lang.reflect.Parameter;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.Map;
import java.util.Set;

import org.eclipse.jface.preference.IPreferenceStore;

import eclipsectlmcp.Activator;
import eclipsectlmcp.preferences.PreferenceConstants;

/**
 * Computes how long a tool invocation may run before it is cancelled.
 * <p>
 * {@link Duration#ZERO} means "no limit". The global default comes from the
 * {@link PreferenceConstants#ECLIPSECTL_MCP_TOOL_TIMEOUT_SECONDS} preference. Tools that accept their own
 * timeout in seconds ({@code timeout} or {@code timeoutSeconds}) are never cut before that timeout: the
 * limit is raised to the requested value plus a grace period, and an explicit value of 0 or less (which
 * such tools treat as "wait forever") disables the limit.
 */
public final class ToolTimeoutPolicy
{
    public static final int DEFAULT_TIMEOUT_SECONDS = 600;
    static final Duration GRACE = Duration.ofSeconds(30);
    private static final Set<String> TIMEOUT_PARAMETERS = Set.of("timeout", "timeoutseconds");

    private ToolTimeoutPolicy() { }

    /** The configured global default; falls back to {@value #DEFAULT_TIMEOUT_SECONDS} s outside the plugin. */
    public static Duration defaultTimeout()
    {
        Activator activator = Activator.getDefault();
        if (activator == null)
            return Duration.ofSeconds(DEFAULT_TIMEOUT_SECONDS);
        IPreferenceStore store = activator.getPreferenceStore();
        String key = PreferenceConstants.ECLIPSECTL_MCP_TOOL_TIMEOUT_SECONDS;
        int seconds = store.contains(key) ? store.getInt(key) : DEFAULT_TIMEOUT_SECONDS;
        return seconds <= 0 ? Duration.ZERO : Duration.ofSeconds(seconds);
    }

    /** Effective limit for one call of {@code method} with {@code args}; {@link Duration#ZERO} means none. */
    public static Duration effectiveTimeout(Method method, Map<String, Object> args, Duration defaultTimeout)
    {
        if (defaultTimeout == null || defaultTimeout.isZero() || defaultTimeout.isNegative())
            return Duration.ZERO;
        Duration effective = defaultTimeout;
        for (Parameter parameter : method.getParameters())
        {
            String name = ToolExecutor.toParamName(parameter);
            if (!TIMEOUT_PARAMETERS.contains(name.toLowerCase()))
                continue;
            Long requested = toSeconds(args.get(name));
            if (requested == null)
                continue;
            if (requested <= 0)
                return Duration.ZERO;
            Duration own = Duration.ofSeconds(requested).plus(GRACE);
            if (own.compareTo(effective) > 0)
                effective = own;
        }
        return effective;
    }

    private static Long toSeconds(Object value)
    {
        if (!(value instanceof Number) && !(value instanceof String))
            return null;
        try
        {
            return new BigDecimal(value.toString().trim()).longValue();
        }
        catch (NumberFormatException e)
        {
            return null; // The tool reports invalid values itself.
        }
    }
}
