using System.Globalization;
using System.Runtime.InteropServices.WindowsRuntime;
using PianoCoach.Input;
using Windows.Devices.Bluetooth;
using Windows.Devices.Bluetooth.Advertisement;
using Windows.Devices.Bluetooth.GenericAttributeProfile;
using Windows.Devices.Enumeration;
using Windows.Devices.Midi;
using Windows.Foundation;

namespace PianoCoach.App;

public enum MidiDeviceKind { Usb, Bluetooth, Fake, ComputerKeyboard }

public sealed record MidiDeviceEntry(MidiDeviceKind Kind, string Id, string Name, ulong BluetoothAddress = 0)
{
    public override string ToString() => $"{Name} ({Kind switch { MidiDeviceKind.Usb => "USB", MidiDeviceKind.Bluetooth => "Bluetooth", MidiDeviceKind.ComputerKeyboard => "QWERTY", _ => "test" }})";
}

/// <summary>
/// Input context, Windows side: discovery and explicit connection (D5, R2.3).
/// USB/OS MIDI via WinRT Windows.Devices.Midi; Bluetooth LE MIDI over GATT directly (no system pairing step).
/// Never opens a device by itself and never swaps a lost device for another one.
/// Every note carries the connection it arrived on; the consumer must check <see cref="IsCurrent"/> right before
/// grading, so notes queued from an old, switched or lost connection are dropped.
/// Events are raised on background threads.
/// </summary>
public sealed class MidiInputService : IDisposable
{
    private const int ServiceAttempts = 4;
    private static readonly TimeSpan ServiceRetryDelay = TimeSpan.FromSeconds(1.5);

    private readonly InputConnections<MidiDeviceEntry, Link> _core = new();

    /// <summary>A note and the connection it arrived on.</summary>
    public event Action<int, NoteMessage>? NoteReceived
    {
        add => _core.NoteReceived += value;
        remove => _core.NoteReceived -= value;
    }

    /// <summary>A sustain pedal value (0–127) and the connection it arrived on.</summary>
    public event Action<int, int>? PedalReceived
    {
        add => _core.PedalReceived += value;
        remove => _core.PedalReceived -= value;
    }

    public event Action<MidiDeviceEntry>? ConnectionLost
    {
        add => _core.ConnectionLost += value;
        remove => _core.ConnectionLost -= value;
    }

    public MidiDeviceEntry? Connected => _core.Connected;

    public bool IsCurrent(int connection) => _core.IsCurrent(connection);

    public static async Task<IReadOnlyList<MidiDeviceEntry>> FindUsbAsync()
    {
        var found = await DeviceInformation.FindAllAsync(MidiInPort.GetDeviceSelector());
        return [.. found.Select(d => new MidiDeviceEntry(MidiDeviceKind.Usb, d.Id, d.Name))];
    }

    /// <summary>
    /// Scans BLE advertisements for <paramref name="duration"/> and lists devices offering the MIDI service (03B80E5A-…).
    /// Unfiltered on purpose: the name can arrive in a packet without the service UUID (see <see cref="BleScanResults"/>).
    /// </summary>
    public static async Task<IReadOnlyList<MidiDeviceEntry>> ScanBluetoothAsync(TimeSpan duration)
    {
        var results = new BleScanResults();
        var watcher = new BluetoothLEAdvertisementWatcher { ScanningMode = BluetoothLEScanningMode.Active };
        watcher.Received += (_, a) =>
            results.Observe(a.BluetoothAddress, a.Advertisement.LocalName, a.Advertisement.ServiceUuids.Contains(BleMidiParser.ServiceUuid));
        watcher.Start();
        try
        {
            await Task.Delay(duration);
        }
        finally
        {
            watcher.Stop();
        }
        var found = new List<MidiDeviceEntry>();
        foreach (var (address, advertised) in results.MidiDevices())
        {
            var name = advertised ?? await CachedNameAsync(address);
            found.Add(new MidiDeviceEntry(MidiDeviceKind.Bluetooth, address.ToString("X12", CultureInfo.InvariantCulture),
                string.IsNullOrEmpty(name) ? $"MIDI device {address:X12}" : name, address));
        }
        return found;
    }

    /// <summary>The name Windows already knows for an address, without connecting; null if none.</summary>
    private static async Task<string?> CachedNameAsync(ulong address)
    {
        try
        {
            using var device = await BluetoothLEDevice.FromBluetoothAddressAsync(address);
            return string.IsNullOrWhiteSpace(device?.Name) ? null : device.Name;
        }
        catch (Exception e) when (e is System.Runtime.InteropServices.COMException or UnauthorizedAccessException)
        {
            return null;
        }
    }

    /// <summary>
    /// Closes the current connection and opens <paramref name="device"/> as a new one. Returns false if a later
    /// connect, a disconnect or disposal replaced this attempt while it was waiting; its resources are then released.
    /// </summary>
    public Task<bool> ConnectAsync(MidiDeviceEntry device) => _core.ConnectAsync(
        device,
        attempt => new Link(device, attempt),
        link => device.Kind switch
        {
            MidiDeviceKind.Fake => OpenFake(link),
            MidiDeviceKind.ComputerKeyboard => OpenKeys(link),
            // Off the UI thread: a Windows MIDI or Bluetooth call that blocks (seen with the FP-10's Windows BLE MIDI
            // port) must not freeze the window, and the timeout and Disconnect must still work.
            MidiDeviceKind.Usb => Task.Run(() => OpenUsbAsync(link)),
            _ => Task.Run(() => OpenBluetoothAsync(link)),
        },
        link => link.Fake?.Start(),
        OpenTimeout(device));

    /// <summary>
    /// How long opening <paramref name="device"/> may take (looking up the piano, its MIDI service, pairing, turning on
    /// notifications) before it is given up and reported, so a call Windows never completes cannot leave Connect waiting
    /// for ever. The fake piano that never answers gives up sooner, for the tests.
    /// </summary>
    public static TimeSpan? OpenTimeout(MidiDeviceEntry device) => device.Kind switch
    {
        MidiDeviceKind.Usb or MidiDeviceKind.Bluetooth => TimeSpan.FromSeconds(30),
        MidiDeviceKind.Fake when device.Id == FakeHangsId => TimeSpan.FromSeconds(10),
        _ => null,
    };

    /// <summary>The fake piano is offered only when the environment variable PIANOCOACH_FAKE_PIANO is 1 (testing without hardware).</summary>
    public static bool FakePianoEnabled => Environment.GetEnvironmentVariable("PIANOCOACH_FAKE_PIANO") == "1";

    /// <summary>
    /// Fake pianos for testing: one that stays connected, one that drops the connection after playing, one that, like
    /// an unpaired FP-10, refuses MIDI from this PC (the demo then plays on the PC), and one that never answers, like a
    /// Bluetooth piano whose connection Windows never completes.
    /// </summary>
    public static IReadOnlyList<MidiDeviceEntry> FakeDevices() =>
    [
        new(MidiDeviceKind.Fake, FakeId, "Fake piano"),
        new(MidiDeviceKind.Fake, FakeDropsId, "Fake piano, drops after playing"),
        new(MidiDeviceKind.Fake, FakeRefusesId, "Fake piano, refuses MIDI from this PC"),
        new(MidiDeviceKind.Fake, FakeHangsId, "Fake piano, never answers"),
        new(MidiDeviceKind.Fake, FakeDrillId, "Fake piano, reads notes"),
        new(MidiDeviceKind.Fake, FakeKeysId, "Fake piano, finds keys"),
        new(MidiDeviceKind.Fake, FakeEarId, "Fake piano, plays it back"),
    ];

    /// <summary>The computer keyboard as a piano (W17); always offered, next to the MIDI devices.</summary>
    public static MidiDeviceEntry ComputerKeyboardDevice { get; } = new(MidiDeviceKind.ComputerKeyboard, "keys", "Computer keyboard");

    /// <summary>The connected computer keyboard, if the current device is it; the window feeds it its key presses.</summary>
    public ComputerKeyboard? ConnectedKeyboard => _core.ConnectedLink?.Keys;

    private const string FakeId = "fake";
    private const string FakeDropsId = "fake-drops";
    private const string FakeRefusesId = "fake-refuses";
    private const string FakeHangsId = "fake-hangs";
    private const string FakeDrillId = "fake-drill";
    private const string FakeKeysId = "fake-keys";
    private const string FakeEarId = "fake-ear";

    /// <summary>The script a fake piano plays when connected; the argument tells whether it should drop the connection at the end.</summary>
    public Func<bool, FakePianoScript>? FakeScript { get; set; }

    /// <summary>The script of the fake piano that answers the note reading drill.</summary>
    public Func<FakePianoScript>? FakeDrillScript { get; set; }

    /// <summary>The script of the fake piano that answers the finding keys drill.</summary>
    public Func<FakePianoScript>? FakeKeysScript { get; set; }

    /// <summary>The script of the fake piano that plays Play it back phrases back.</summary>
    public Func<FakePianoScript>? FakeEarScript { get; set; }

    /// <summary>MIDI out to the connected piano (the demo plays there), or null if none is connected or it has no MIDI in.</summary>
    public PianoOut? ConnectedOut => _core.ConnectedLink?.Out;

    /// <summary>
    /// Why the connected piano's MIDI out is unavailable although it may have one (lookup, open or the Bluetooth check
    /// write failed), else null. The demo then plays on the PC, and the app says why.
    /// </summary>
    public string? ConnectedOutProblem => _core.ConnectedLink?.OutProblem;

    /// <summary>The connected fake piano, if the current device is one.</summary>
    public FakePiano? ConnectedFakePiano => _core.ConnectedLink?.Fake?.Piano;

    private Task OpenFake(Link link)
    {
        if (link.Device.Id == FakeHangsId)
        {
            return new TaskCompletionSource().Task;
        }
        if (link.Device.Id == FakeRefusesId)
        {
            link.Fake = new FakePianoLink(new FakePiano(new FakePianoScript([])), link.Attempt);
            link.FakeRefuses = true;
            link.OutProblem = BleMidiOutCheck.Problem(false, true, BleMidiOutCheck.InsufficientAuthentication, paired: false);
            return Task.CompletedTask;
        }
        var script = link.Device.Id switch
        {
            FakeDrillId => FakeDrillScript?.Invoke(),
            FakeKeysId => FakeKeysScript?.Invoke(),
            FakeEarId => FakeEarScript?.Invoke(),
            _ => FakeScript?.Invoke(link.Device.Id == FakeDropsId),
        };
        link.Fake = new FakePianoLink(new FakePiano(script ?? new FakePianoScript([])), link.Attempt);
        return Task.CompletedTask;
    }

    private static Task OpenKeys(Link link)
    {
        link.Keys = new ComputerKeyboard(link.Attempt.Emit);
        return Task.CompletedTask;
    }

    private static async Task OpenUsbAsync(Link link)
    {
        var device = link.Device;
        link.UsbPort = await MidiInPort.FromIdAsync(device.Id)
            ?? throw new InvalidOperationException($"Could not open {device.Name}. Another app may be using it.");
        link.Attempt.EnsureCurrent();
        link.UsbMessage = (_, a) => link.Attempt.Emit(a.Message.RawData.ToArray());
        link.UsbPort.MessageReceived += link.UsbMessage;
        link.UsbWatcher = DeviceInformation.CreateWatcher(MidiInPort.GetDeviceSelector());
        link.UsbAdded = (_, _) => { };
        link.UsbRemoved = (_, u) =>
        {
            if (u.Id == device.Id)
            {
                link.Attempt.Lost();
            }
        };
        (link.UsbOut, link.OutProblem) = await OpenUsbOutAsync(device);
        link.Attempt.EnsureCurrent();
        link.UsbWatcher.Added += link.UsbAdded;
        link.UsbWatcher.Removed += link.UsbRemoved;
        link.UsbWatcher.Start();
    }

    /// <summary>The MIDI out port of the same device as the input <paramref name="device"/> (<see cref="PianoOutSelection"/>).</summary>
    private static Task<PianoOutResult> OpenUsbOutAsync(MidiDeviceEntry device)
    {
        const string container = "System.Devices.ContainerId";
        static MidiPortInfo Info(DeviceInformation d) =>
            new(d.Id, d.Name, d.Properties.TryGetValue(container, out var c) && c is Guid g ? g : null);
        return PianoOutSelection.OpenAsync(
            async () => Info(await DeviceInformation.CreateFromIdAsync(device.Id, [container])),
            async () => [.. (await DeviceInformation.FindAllAsync(MidiOutPort.GetDeviceSelector(), [container])).Select(Info)],
            async port => await MidiOutPort.FromIdAsync(port.Id) is { } opened ? new UsbPianoOut(opened) : null);
    }

    private static async Task OpenBluetoothAsync(Link link)
    {
        var device = link.Device;
        link.BleDevice = await BluetoothLEDevice.FromBluetoothAddressAsync(device.BluetoothAddress)
            ?? throw new InvalidOperationException($"{device.Name} is not reachable.");
        link.Attempt.EnsureCurrent();
        link.BleSession = await GattSession.FromDeviceIdAsync(link.BleDevice.BluetoothDeviceId);
        link.Attempt.EnsureCurrent();
        link.BleSession.MaintainConnection = true;

        // Right after a previous connection to the same piano closes, Windows reconnects in a flapping state for a
        // couple of seconds and reports no services (seen on the FP-10). Retry briefly before giving up.
        GattDeviceServicesResult services;
        for (var attempt = 1; ; attempt++)
        {
            services = await link.BleDevice.GetGattServicesForUuidAsync(BleMidiParser.ServiceUuid, BluetoothCacheMode.Uncached);
            // Every service object handed out is ours to dispose, used or not, whatever happens next.
            foreach (var service in services.Services)
            {
                link.BleServices.Add(service);
            }
            link.Attempt.EnsureCurrent();
            if ((services.Status == GattCommunicationStatus.Success && services.Services.Count > 0) || attempt == ServiceAttempts)
            {
                break;
            }
            await Task.Delay(ServiceRetryDelay);
            link.Attempt.EnsureCurrent();
        }
        if (services.Status != GattCommunicationStatus.Success || services.Services.Count == 0)
        {
            throw new InvalidOperationException($"{device.Name} has no MIDI service ({services.Status}).");
        }
        var characteristics = await services.Services[0].GetCharacteristicsForUuidAsync(BleMidiParser.CharacteristicUuid, BluetoothCacheMode.Uncached);
        link.Attempt.EnsureCurrent();
        if (characteristics.Status != GattCommunicationStatus.Success || characteristics.Characteristics.Count == 0)
        {
            throw new InvalidOperationException($"{device.Name} has no MIDI I/O characteristic ({characteristics.Status}).");
        }

        var characteristic = characteristics.Characteristics[0];
        // The FP-10 drops MIDI from a PC it is not paired with, so pair here ("Just Works", no Windows Settings step).
        var paired = await PairAsync(link.BleDevice);
        link.Attempt.EnsureCurrent();
        var parser = new BleMidiParser();
        link.BleCharacteristic = characteristic;
        link.BleValueChanged = (_, a) =>
        {
            List<byte[]> messages;
            lock (parser)
            {
                messages = [.. parser.Feed(a.CharacteristicValue.ToArray())];
            }
            foreach (var message in messages)
            {
                link.Attempt.Emit(message);
            }
        };
        characteristic.ValueChanged += link.BleValueChanged;
        var status = await characteristic.WriteClientCharacteristicConfigurationDescriptorAsync(GattClientCharacteristicConfigurationDescriptorValue.Notify);
        link.Attempt.EnsureCurrent();
        if (status != GattCommunicationStatus.Success)
        {
            throw new InvalidOperationException($"{device.Name} refused MIDI notifications ({status}).");
        }
        link.BleStatusChanged = (d, _) =>
        {
            if (d.ConnectionStatus == BluetoothConnectionStatus.Disconnected)
            {
                link.Attempt.Lost();
            }
        };
        link.BleDevice.ConnectionStatusChanged += link.BleStatusChanged;
        var properties = characteristic.CharacteristicProperties;
        if (!properties.HasFlag(GattCharacteristicProperties.WriteWithoutResponse) && !properties.HasFlag(GattCharacteristicProperties.Write))
        {
            link.OutProblem = "its MIDI characteristic does not accept writes";
            return;
        }
        var check = await characteristic.WriteValueWithResultAsync(
            BleMidiParser.Encode([.. PianoOut.AllNotesOff], Environment.TickCount64).AsBuffer(), GattWriteOption.WriteWithResponse);
        link.Attempt.EnsureCurrent();
        link.OutProblem = BleMidiOutCheck.Problem(check.Status == GattCommunicationStatus.Success,
            check.Status != GattCommunicationStatus.Unreachable, check.ProtocolError, paired, check.Status.ToString());
        if (link.OutProblem is null)
        {
            link.BleOut = BlePianoOut.Create(characteristic);
        }
    }

    /// <summary>Pairs an unpaired piano that offers "Just Works" pairing; true if it is paired afterwards.</summary>
    private static async Task<bool> PairAsync(BluetoothLEDevice device)
    {
        var pairing = device.DeviceInformation.Pairing;
        if (pairing.IsPaired)
        {
            return true;
        }
        if (!pairing.CanPair)
        {
            return false;
        }
        void Confirm(DeviceInformationCustomPairing _, DevicePairingRequestedEventArgs a) => a.Accept();
        pairing.Custom.PairingRequested += Confirm;
        try
        {
            var result = await pairing.Custom.PairAsync(DevicePairingKinds.ConfirmOnly, DevicePairingProtectionLevel.Encryption);
            return result.Status is DevicePairingResultStatus.Paired or DevicePairingResultStatus.AlreadyPaired;
        }
        catch (Exception e) when (e is System.Runtime.InteropServices.COMException or UnauthorizedAccessException or InvalidOperationException)
        {
            return false;
        }
        finally
        {
            pairing.Custom.PairingRequested -= Confirm;
        }
    }

    public void Disconnect() => _core.Disconnect();

    public void Dispose() => _core.Dispose();

    /// <summary>The resources and callbacks of one connection; released together, at most once.</summary>
    private sealed class Link(MidiDeviceEntry device, InputAttempt attempt) : IDisposable
    {
        public MidiDeviceEntry Device { get; } = device;
        public InputAttempt Attempt { get; } = attempt;
        public MidiInPort? UsbPort { get; set; }
        public TypedEventHandler<MidiInPort, MidiMessageReceivedEventArgs>? UsbMessage { get; set; }
        public DeviceWatcher? UsbWatcher { get; set; }
        public TypedEventHandler<DeviceWatcher, DeviceInformation>? UsbAdded { get; set; }
        public TypedEventHandler<DeviceWatcher, DeviceInformationUpdate>? UsbRemoved { get; set; }
        public BluetoothLEDevice? BleDevice { get; set; }
        public TypedEventHandler<BluetoothLEDevice, object>? BleStatusChanged { get; set; }
        public GattSession? BleSession { get; set; }
        public List<GattDeviceService> BleServices { get; } = [];
        public GattCharacteristic? BleCharacteristic { get; set; }
        public TypedEventHandler<GattCharacteristic, GattValueChangedEventArgs>? BleValueChanged { get; set; }
        public FakePianoLink? Fake { get; set; }
        public ComputerKeyboard? Keys { get; set; }
        public PianoOut? UsbOut { get; set; }
        public PianoOut? BleOut { get; set; }
        public string? OutProblem { get; set; }
        public bool FakeRefuses { get; set; }

        public PianoOut? Out => FakeRefuses ? null : Fake?.Out ?? UsbOut ?? BleOut;

        /// <summary>
        /// Releases what the link holds. It can run again: an open that was given up on (timed out or replaced) may still
        /// finish and set more resources, which the next call releases.
        /// </summary>
        public void Dispose()
        {
            // First, while the device is still open: release the piano's notes and send All Notes Off.
            UsbOut?.Dispose();
            UsbOut = null;
            BleOut?.Dispose();
            BleOut = null;
            Fake?.Dispose();
            Fake = null;
            Keys?.ReleaseAll();
            if (UsbWatcher is not null)
            {
                if (UsbAdded is not null)
                {
                    UsbWatcher.Added -= UsbAdded;
                }
                if (UsbRemoved is not null)
                {
                    UsbWatcher.Removed -= UsbRemoved;
                }
                if (UsbWatcher.Status is DeviceWatcherStatus.Started or DeviceWatcherStatus.EnumerationCompleted)
                {
                    UsbWatcher.Stop();
                }
                UsbWatcher = null;
            }
            if (UsbPort is not null)
            {
                if (UsbMessage is not null)
                {
                    UsbPort.MessageReceived -= UsbMessage;
                }
                UsbPort.Dispose();
                UsbPort = null;
            }
            if (BleCharacteristic is not null && BleValueChanged is not null)
            {
                BleCharacteristic.ValueChanged -= BleValueChanged;
            }
            BleCharacteristic = null;
            if (BleDevice is not null && BleStatusChanged is not null)
            {
                BleDevice.ConnectionStatusChanged -= BleStatusChanged;
            }
            BleStatusChanged = null;
            foreach (var service in BleServices)
            {
                service.Dispose();
            }
            BleServices.Clear();
            BleSession?.Dispose();
            BleSession = null;
            BleDevice?.Dispose();
            BleDevice = null;
        }
    }
}

/// <summary>MIDI out over the piano's USB MIDI port.</summary>
internal sealed class UsbPianoOut(IMidiOutPort port) : PianoOut
{
    protected override void Write(byte[] message) => port.SendBuffer(message.AsBuffer());

    protected override void Release() => port.Dispose();
}

/// <summary>
/// MIDI out over BLE-MIDI: each message is one packet written to the MIDI I/O characteristic (without response if the
/// piano allows it), queued and written in order (<see cref="QueuedPianoOut"/>). A write the piano does not accept
/// (any status other than Success) faults the output; closing waits at most 500 ms for All Notes Off to be written.
/// </summary>
internal static class BlePianoOut
{
    private static readonly TimeSpan DrainTimeout = TimeSpan.FromMilliseconds(500);

    public static QueuedPianoOut Create(GattCharacteristic characteristic)
    {
        var option = characteristic.CharacteristicProperties.HasFlag(GattCharacteristicProperties.WriteWithoutResponse)
            ? GattWriteOption.WriteWithoutResponse
            : GattWriteOption.WriteWithResponse;
        return new QueuedPianoOut(async message =>
        {
            var result = await characteristic.WriteValueWithResultAsync(BleMidiParser.Encode(message, Environment.TickCount64).AsBuffer(), option);
            if (result.Status != GattCommunicationStatus.Success)
            {
                throw new IOException($"the piano did not accept a MIDI write ({result.Status}" +
                    (result.ProtocolError is { } p ? $", protocol error {p}" : "") + ")");
            }
        }, DrainTimeout);
    }
}
