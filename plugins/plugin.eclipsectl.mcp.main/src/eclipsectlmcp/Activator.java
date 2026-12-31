package eclipsectlmcp;

import org.eclipse.debug.core.DebugPlugin;
import org.eclipse.debug.core.ILaunchManager;
import org.eclipse.e4.core.contexts.ContextInjectionFactory;
import org.eclipse.e4.core.contexts.EclipseContextFactory;
import org.eclipse.e4.core.contexts.IEclipseContext;
import org.eclipse.ui.IWorkbench;
import org.eclipse.ui.PlatformUI;
import org.eclipse.ui.plugin.AbstractUIPlugin;
import org.osgi.framework.BundleContext;

import eclipsectlmcp.mcp.ToolProgress;
import eclipsectlmcp.mcp.ToolThreadPool;
import eclipsectlmcp.mcp.services.LaunchHistory;
import eclipsectlmcp.mcp.services.LaunchLogRegistry;
import eclipsectlmcp.mcp.services.TemporaryLaunchConfigurations;
import eclipsectlmcp.preferences.mcp.McpHttpServerPreferencePresenter;
import eclipsectlmcp.preferences.mcp.McpServerPreferencePresenter;
import eclipsectlmcp.preferences.tmux.TmuxPreferencePresenter;

public class Activator extends AbstractUIPlugin 
{
    private static Activator plugin = null;
    private ILaunchManager launchManager;
    
    @Override
    public void start(BundleContext context) throws Exception 
    {
        super.start(context);
        plugin = this;
        launchManager = DebugPlugin.getDefault().getLaunchManager();
        LaunchHistory.getInstance().start(launchManager);
        TemporaryLaunchConfigurations.getInstance().start();
    }

    @Override
    public void stop(BundleContext context) throws Exception
    {
        ToolThreadPool.shutdown();
        ToolProgress.shutdown();
        // Close the launch logs, then delete the temporary test configurations no running launch uses.
        LaunchLogRegistry.getInstance().shutdown();
        TemporaryLaunchConfigurations.getInstance().stop();
        LaunchHistory.getInstance().stop(launchManager);
        plugin = null;
        super.stop(context);
    }
    
    public static Activator getDefault()
    {
        return plugin;
    }

    public McpHttpServerPreferencePresenter getHttpMcpServerPreferencePresenter()
    {
        return make( McpHttpServerPreferencePresenter.class );
    }

    public McpServerPreferencePresenter getMCPServerPreferencePresenter()
    {
        return make( McpServerPreferencePresenter.class );
    }

    public TmuxPreferencePresenter getTmuxPreferencePresenter()
    {
        return make( TmuxPreferencePresenter.class );
    }
    
    public <T> T make ( Class<T> clazz )
    {
        IEclipseContext eclipseContext;
        try
        {
            IWorkbench workbench = PlatformUI.getWorkbench();
            eclipseContext = workbench.getService( IEclipseContext.class );
        }
        catch ( Exception e )
        {
            BundleContext bundleContext = getBundle().getBundleContext();
            eclipseContext =  EclipseContextFactory.getServiceContext( bundleContext );
        }
        T instance = ContextInjectionFactory.make( clazz, eclipseContext );
        return instance;
    }
}
