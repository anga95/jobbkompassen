$ErrorActionPreference = 'Stop'

function Get-NetworkResume {
    $boot = (Get-CimInstance Win32_OperatingSystem -Property LastBootUpTime).LastBootUpTime
    if (!$boot) { throw 'Windows starttid saknas.' }
    $event = Get-WinEvent -FilterHashtable @{
        LogName = 'System'
        ProviderName = 'Microsoft-Windows-Power-Troubleshooter'
        Id = 1
        StartTime = $boot
    } -MaxEvents 1 -ErrorAction SilentlyContinue
    if (!$event) { return 0 }

    $fields = @{}
    foreach ($field in ([xml]$event.ToXml()).Event.EventData.Data) {
        $fields[$field.Name] = $field.'#text'
    }
    $adapters = Get-CimInstance Win32_NetworkAdapter -Filter 'PhysicalAdapter = TRUE AND AdapterTypeID = 0'
    if (!$fields.WakeTime -or $fields.WakeSourceText -notin @($adapters | ForEach-Object Name)) {
        return 0
    }
    return ([DateTimeOffset]::Parse($fields.WakeTime)).ToUnixTimeMilliseconds()
}

function Test-UserSession {
    Add-Type -TypeDefinition @'
using System;
using System.ComponentModel;
using System.Runtime.InteropServices;

public static class WindowsSessions {
    [StructLayout(LayoutKind.Sequential)]
    private struct Session {
        public int ExecEnvId, State, SessionId;
        public IntPtr Name, Host, User, Domain, Farm;
    }

    [DllImport("wtsapi32.dll", ExactSpelling=true, SetLastError=true)]
    private static extern bool WTSEnumerateSessionsExW(IntPtr server, ref int level,
        int filter, out IntPtr sessions, out int count);

    [DllImport("wtsapi32.dll", ExactSpelling=true)]
    private static extern bool WTSFreeMemoryExW(int type, IntPtr sessions, int count);

    public static bool HasUser() {
        int level = 1, count;
        IntPtr sessions;
        if (!WTSEnumerateSessionsExW(IntPtr.Zero, ref level, 0, out sessions, out count))
            throw new Win32Exception(Marshal.GetLastWin32Error());
        try {
            if (count == 0 || sessions == IntPtr.Zero)
                throw new InvalidOperationException("Windows session list unavailable");
            int size = Marshal.SizeOf(typeof(Session));
            for (int i = 0; i < count; i++) {
                var item = (Session)Marshal.PtrToStructure(IntPtr.Add(sessions, i * size), typeof(Session));
                if (!String.IsNullOrEmpty(Marshal.PtrToStringUni(item.User)))
                    return true;
            }
            return false;
        } finally {
            // WTSTypeSessionInfoLevel1
            WTSFreeMemoryExW(2, sessions, count);
        }
    }
}
'@
    return [WindowsSessions]::HasUser()
}

$request = $env:SSH_ORIGINAL_COMMAND
if ($request -ceq 'session-status') {
    if (Test-UserSession) { Write-Output 'SESSION OCCUPIED' }
    else { Write-Output 'SESSION CLEAR' }
    exit 0
}
if ($request -ceq 'status') {
    Write-Output "RESUME $(Get-NetworkResume)"
    exit 0
}

if ($request -cmatch '^(renew-awake|release-awake) ([0-9a-f]{32})$') {
    $signalName = "Global\Jobbkompassen.$($Matches[1]).$($Matches[2])"
    $signal = [Threading.EventWaitHandle]::OpenExisting($signalName, [Security.AccessControl.EventWaitHandleRights]::Modify)
    try {
        if (!$signal.Set()) { throw 'Kunde inte signalera Windows-spärren.' }
        Write-Output 'AWAKE SIGNALLED'
    } finally {
        $signal.Dispose()
    }
    exit 0
}

$hold = $request -cmatch '^keep-awake ([0-9a-f]{32})$'
if ($hold) { $leaseId = $Matches[1] }
if (!$hold) {
    if ($request -cnotmatch '^sleep ([1-9][0-9]{0,12})$') { throw 'Ogiltigt kommando.' }
    $requestedResume = [long]$Matches[1]
}

Add-Type -TypeDefinition @'
using System;
using System.Diagnostics;
using System.Runtime.InteropServices;
using System.Threading;

public static class JobbkompassenPower {
    private const uint Continuous = 0x80000000;
    private const uint SystemRequired = 1;

    [DllImport("kernel32.dll")]
    private static extern uint SetThreadExecutionState(uint flags);

    public static Mutex Acquire() {
        var mutex = new Mutex(false, @"Global\Jobbkompassen.WindowsAiActivity");
        try {
            if (mutex.WaitOne(0)) return mutex;
        } catch (AbandonedMutexException) {
            return mutex;
        }
        mutex.Dispose();
        throw new InvalidOperationException("Windows-ai används av en annan körning.");
    }

    public static void KeepAwake(string leaseId) {
        using (var renew = new EventWaitHandle(false, EventResetMode.AutoReset,
                @"Global\Jobbkompassen.renew-awake." + leaseId))
        using (var release = new EventWaitHandle(false, EventResetMode.ManualReset,
                @"Global\Jobbkompassen.release-awake." + leaseId)) {
            if (SetThreadExecutionState(Continuous | SystemRequired) == 0)
                throw new InvalidOperationException("Windows kunde inte hållas vaket.");
            try {
                var elapsed = Stopwatch.StartNew();
                var signals = new WaitHandle[] { release, renew };
                Console.WriteLine("AWAKE HELD");
                Console.Out.Flush();
                while (elapsed.Elapsed < TimeSpan.FromHours(6)
                        && WaitHandle.WaitAny(signals, TimeSpan.FromSeconds(60)) == 1) {
                }
            } finally {
                SetThreadExecutionState(Continuous);
            }
        }
    }
}
'@

$lock = [JobbkompassenPower]::Acquire()
try {
    if ($hold) {
        [JobbkompassenPower]::KeepAwake($leaseId)
    } else {
        if ($requestedResume -ne (Get-NetworkResume)) { throw 'Annan väckningshändelse.' }
        if (Test-UserSession) { throw 'Windows har en interaktiv session.' }
        Add-Type -AssemblyName System.Windows.Forms
        if (![System.Windows.Forms.Application]::SetSuspendState('Suspend', $false, $false)) {
            throw 'Windows kunde inte försättas i strömsparläge.'
        }
        Write-Output 'SLEEP ACCEPTED'
    }
} finally {
    $lock.ReleaseMutex()
    $lock.Dispose()
}
