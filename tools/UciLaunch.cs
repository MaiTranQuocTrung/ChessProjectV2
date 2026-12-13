using System;
using System.Diagnostics;
using System.IO;
using System.Threading;

// OpenBench keeps only this executable. The jar is copied to a fixed path
// by the Makefile before the build directory is deleted.
// Streams are copied as bytes. Console.ReadLine/WriteLine share one lock and
// stall the engine when both sides of the pipe are busy.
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

        Process process = Process.Start(psi);
        Stream childIn = process.StandardInput.BaseStream;
        Stream childOut = process.StandardOutput.BaseStream;
        Stream childErr = process.StandardError.BaseStream;

        Thread toChild = new Thread(() => Copy(Console.OpenStandardInput(), childIn));
        Thread toParent = new Thread(() => Copy(childOut, Console.OpenStandardOutput()));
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
