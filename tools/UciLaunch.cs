using System;
using System.Diagnostics;
using System.IO;
using System.Runtime.InteropServices;
using System.Threading;
using Microsoft.Win32.SafeHandles;

// OpenBench keeps only this executable. The jar is copied to a fixed path
// by the Makefile before the build directory is deleted.
// Console.In and Console.Out share one lock, and so do the streams from
// Console.OpenStandardInput/Output. Two copy threads then deadlock, and the
// engine sits forever in readLine. These handles are raw pipes.
class UciLaunch
{
    const int STD_INPUT_HANDLE = -10;
    const int STD_OUTPUT_HANDLE = -11;

    [DllImport("kernel32.dll", SetLastError = true)]
    static extern IntPtr GetStdHandle(int nStdHandle);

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

        Process process = Process.Start(psi);
        Stream childIn = process.StandardInput.BaseStream;
        Stream childOut = process.StandardOutput.BaseStream;
        Stream childErr = process.StandardError.BaseStream;
        Stream parentIn = new FileStream(new SafeFileHandle(GetStdHandle(STD_INPUT_HANDLE), false), FileAccess.Read, 4096, false);
        Stream parentOut = new FileStream(new SafeFileHandle(GetStdHandle(STD_OUTPUT_HANDLE), false), FileAccess.Write, 4096, false);

        Thread toChild = new Thread(() => Copy(parentIn, childIn));
        Thread toParent = new Thread(() => Copy(childOut, parentOut));
        Thread drainErr = new Thread(() => Copy(childErr, Stream.Null));
        toChild.IsBackground = true;
        toParent.IsBackground = true;
        drainErr.IsBackground = true;
        toChild.Start();
        toParent.Start();
        drainErr.Start();

        process.WaitForExit();
        toParent.Join();
        drainErr.Join();
        return process.ExitCode;
    }

    static void Copy(Stream source, Stream destination)
    {
        try
        {
            byte[] buffer = new byte[8192];
            int count;
            while ((count = source.Read(buffer, 0, buffer.Length)) > 0)
            {
                destination.Write(buffer, 0, count);
                destination.Flush();
            }
        }
        catch (IOException)
        {
        }
        try
        {
            destination.Close();
        }
        catch (IOException)
        {
        }
    }
}
