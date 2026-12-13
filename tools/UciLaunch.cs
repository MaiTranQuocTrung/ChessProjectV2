using System;
using System.Diagnostics;
using System.Text;
using System.Threading;

// OpenBench keeps only this executable. The jar is copied to a fixed path
// by the Makefile before the build directory is deleted.
class UciLaunch
{
    static int Main(string[] args)
    {
        var psi = new ProcessStartInfo();
        psi.FileName = @"C:\Users\ASUS\.jdks\openjdk-26.0.2\bin\java.exe";
        psi.Arguments = "-Xms64m -Xmx1024m -cp \"C:\\Users\\ASUS\\ChessTuning\\OpenBench\\Engines\\KingBob.jar\" ChessEngine.UciTuner " + string.Join(" ", args);
        psi.WorkingDirectory = @"C:\Users\ASUS\ChessTuning\OpenBench\Engines";
        psi.UseShellExecute = false;
        psi.CreateNoWindow = true;
        psi.RedirectStandardInput = true;
        psi.RedirectStandardOutput = true;
        psi.RedirectStandardError = true;
        psi.StandardOutputEncoding = new UTF8Encoding(false);
        psi.StandardErrorEncoding = new UTF8Encoding(false);

        Process process = Process.Start(psi);
        var stdoutThread = new Thread(() =>
        {
            string read;
            while ((read = process.StandardOutput.ReadLine()) != null)
            {
                Console.Out.WriteLine(read);
                Console.Out.Flush();
            }
        });
        stdoutThread.IsBackground = true;
        stdoutThread.Start();
        var stderrThread = new Thread(() =>
        {
            while (process.StandardError.ReadLine() != null)
            {
            }
        });
        stderrThread.IsBackground = true;
        stderrThread.Start();

        if (args.Length > 0 && args[0] == "bench")
        {
            process.WaitForExit();
            stdoutThread.Join();
            stderrThread.Join();
            return process.ExitCode;
        }

        string line;
        while ((line = Console.In.ReadLine()) != null)
        {
            process.StandardInput.WriteLine(line);
            process.StandardInput.Flush();
        }
        process.StandardInput.Close();
        process.WaitForExit();
        stdoutThread.Join();
        stderrThread.Join();
        return process.ExitCode;
    }
}
