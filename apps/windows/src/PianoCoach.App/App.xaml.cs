using System.Reflection;
using Microsoft.UI.Xaml;

namespace PianoCoach.App;

public partial class App : Application
{
    private MainWindow? _window;

    public App()
    {
        // The log lives next to the practice history (a scratch folder in test mode).
        AppLog.Current = new AppLog(Path.Combine(MainWindow.HistoryDir, "logs"));
        // Which copy of the app this is and where it keeps its data, so a log line is never mistaken for another install's.
        var build = typeof(App).Assembly.GetCustomAttribute<AssemblyInformationalVersionAttribute>()?.InformationalVersion
            ?? $"{typeof(App).Assembly.GetName().Version}";
        AppLog.Current.Info($"Piano Coach {build} starting: pid {Environment.ProcessId}, data {MainWindow.HistoryDir}, exe {Environment.ProcessPath}");
        InitializeComponent();
        // A failure in a UI callback is logged and shown; the app keeps running instead of closing (or freezing while
        // Windows writes a crash dump).
        UnhandledException += OnUnhandledException;
        TaskScheduler.UnobservedTaskException += (_, e) =>
        {
            AppLog.Current.Error("Unobserved task", e.Exception);
            e.SetObserved();
        };
        AppDomain.CurrentDomain.UnhandledException += (_, e) =>
            AppLog.Current.Error("Unhandled, the app closes", e.ExceptionObject as Exception ?? new InvalidOperationException($"{e.ExceptionObject}"));
    }

    protected override void OnLaunched(LaunchActivatedEventArgs args)
    {
        _window = new MainWindow();
        _window.Activate();
    }

    private void OnUnhandledException(object sender, Microsoft.UI.Xaml.UnhandledExceptionEventArgs e)
    {
        e.Handled = true;
        AppLog.Current.Error("Unhandled", e.Exception);
        _window?.ReportFailure("App", e.Exception);
    }
}
