package eclipsectlmcp.mcp.services;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import org.eclipse.debug.core.DebugEvent;
import org.eclipse.debug.core.DebugPlugin;
import org.eclipse.debug.core.ILaunch;
import org.eclipse.debug.core.IStreamListener;
import org.eclipse.debug.core.Launch;
import org.eclipse.debug.core.model.IProcess;
import org.eclipse.debug.core.model.IStreamMonitor;
import org.eclipse.debug.core.model.IStreamsProxy;

/**
 * A process for launch tests, without JVM. Its stream monitors behave like the Eclipse ones: they append to
 * their buffer and notify their listeners while holding their own lock. {@link #exit} fires the TERMINATE
 * event Eclipse fires, so a real {@link Launch} reports its termination to the launch listeners.
 */
final class FakeProcess implements IProcess {

    /** A stream monitor; an unbuffered one keeps no contents, like a monitor the console already read. */
    static final class Monitor implements IStreamMonitor {
        private final List<IStreamListener> listeners = new CopyOnWriteArrayList<>();
        private final StringBuilder contents = new StringBuilder();
        private final boolean buffered;

        Monitor(boolean buffered) {
            this.buffered = buffered;
        }

        synchronized void append(String text) {
            if (buffered) {
                contents.append(text);
            }
            for (IStreamListener listener : listeners) {
                listener.streamAppended(text, this);
            }
        }

        @Override
        public synchronized void addListener(IStreamListener listener) {
            listeners.add(listener);
        }

        @Override
        public synchronized void removeListener(IStreamListener listener) {
            listeners.remove(listener);
        }

        @Override
        public synchronized String getContents() {
            return contents.toString();
        }

        /** Listeners of the launch logs; the Eclipse console of a registered launch adds its own. */
        int logListenerCount() {
            return (int) listeners.stream()
                    .filter(listener -> listener.getClass().getName().startsWith(LaunchLog.class.getName()))
                    .count();
        }
    }

    final Monitor out;
    final Monitor err;
    private final ILaunch launch;
    private final Map<String, String> attributes = new HashMap<>();
    private volatile boolean terminated;
    private volatile int exitValue;

    FakeProcess(ILaunch launch, boolean buffered) {
        this.launch = launch;
        this.out = new Monitor(buffered);
        this.err = new Monitor(buffered);
    }

    /** Creates a buffered process and adds it to {@code launch}. */
    static FakeProcess addTo(Launch launch) {
        FakeProcess process = new FakeProcess(launch, true);
        launch.addProcess(process);
        return process;
    }

    /** Terminates without firing the event: for a process that ended before anyone listened. */
    void endSilently(int code) {
        exitValue = code;
        terminated = true;
    }

    void exit(int code) {
        endSilently(code);
        DebugPlugin.getDefault().fireDebugEventSet(new DebugEvent[] { new DebugEvent(this, DebugEvent.TERMINATE) });
    }

    @Override
    public String getLabel() {
        return "fake process";
    }

    @Override
    public ILaunch getLaunch() {
        return launch;
    }

    @Override
    public IStreamsProxy getStreamsProxy() {
        return new IStreamsProxy() {
            @Override public IStreamMonitor getOutputStreamMonitor() { return out; }
            @Override public IStreamMonitor getErrorStreamMonitor() { return err; }
            @Override public void write(String input) { }
        };
    }

    @Override
    public synchronized void setAttribute(String key, String value) {
        attributes.put(key, value);
    }

    @Override
    public synchronized String getAttribute(String key) {
        return attributes.get(key);
    }

    @Override
    public int getExitValue() {
        return exitValue;
    }

    @Override
    public <T> T getAdapter(Class<T> adapter) {
        return null;
    }

    @Override
    public boolean canTerminate() {
        return !terminated;
    }

    @Override
    public boolean isTerminated() {
        return terminated;
    }

    @Override
    public void terminate() {
        exit(143);
    }
}
