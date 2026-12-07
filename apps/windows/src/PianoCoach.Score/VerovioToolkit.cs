using System.Runtime.InteropServices;
using System.Text.Json;

namespace PianoCoach.Score;

/// <summary>
/// Thin wrapper over Verovio's C API (tools/c_wrapper.h) in a separately shipped verovio.dll (LGPL-3.0, dynamically linked).
/// One instance per score; not thread-safe.
/// </summary>
public sealed partial class VerovioToolkit : IDisposable
{
    private const string Lib = "verovio";
    private IntPtr _tk;

    /// <summary>Loads verovio.dll from <paramref name="directory"/> instead of the default probing paths. Call once, before first use.</summary>
    public static void UseLibraryFrom(string directory) =>
        NativeLibrary.SetDllImportResolver(typeof(VerovioToolkit).Assembly, (name, _, _) =>
            name == Lib ? NativeLibrary.Load(Path.Combine(directory, "verovio.dll")) : IntPtr.Zero);

    /// <param name="resourcePath">Verovio's data/ folder (fonts and glyphs).</param>
    public VerovioToolkit(string resourcePath)
    {
        _tk = Native.ConstructorResourcePath(resourcePath);
        if (_tk == IntPtr.Zero)
        {
            throw new InvalidOperationException("Verovio could not start.");
        }

        ResourcePath = resourcePath;
    }

    /// <summary>Verovio's data/ folder this toolkit was started with.</summary>
    public string ResourcePath { get; }

    public string Version => Str(Native.GetVersion(Handle));

    /// <summary>Same options as fixtures/tools/export_verovio.py (xmlIdSeed 1) plus layout options.</summary>
    /// <remarks>
    /// Verovio's id counter is per thread, and a thread's first element reseeds it at random, which would undo the
    /// xmlIdSeed set here on a thread that has not made one yet (the loader runs on pool threads): such a thread first
    /// loads a one-note score, so its ids follow the seed. Every caller loads a score after setting the options.
    /// </remarks>
    public void SetOptions(System.Text.Json.Nodes.JsonObject options)
    {
        if (!t_madeElements)
        {
            Native.LoadData(Handle, WarmUpScore);
            t_madeElements = true;
        }

        if (!Native.SetOptions(Handle, options.ToJsonString()))
        {
            throw new ArgumentException("Verovio rejected the options.");
        }
    }

    [ThreadStatic]
    private static bool t_madeElements;

    private const string WarmUpScore = """<mei xmlns="http://www.music-encoding.org/ns/mei" meiversion="5.0"><music><body><mdiv><score><scoreDef><staffGrp><staffDef n="1" lines="5" clef.shape="G" clef.line="2"/></staffGrp></scoreDef><section><measure n="1"><staff n="1"><layer n="1"><note pname="c" oct="4" dur="4"/></layer></staff></measure></section></score></mdiv></body></music></mei>""";

    public void LoadData(string data)
    {
        if (!Native.LoadData(Handle, data))
        {
            throw new FormatException("Verovio could not load the score: " + Log());
        }
    }

    public int PageCount => Native.GetPageCount(Handle);
    public string RenderToSvg(int page) => Str(Native.RenderToSvg(Handle, page, false));
    public string RenderToTimemap() => Str(Native.RenderToTimemap(Handle, """{"includeMeasures":true,"includeRests":false}"""));
    public string GetMei() => Str(Native.GetMei(Handle, "{}"));
    public int GetPageWithElement(string id) => Native.GetPageWithElement(Handle, id);

    public int GetMidiPitch(string noteId)
    {
        using var doc = JsonDocument.Parse(Str(Native.GetMidiValuesForElement(Handle, noteId)));
        return doc.RootElement.GetProperty("pitch").GetInt32();
    }

    /// <summary>Loads a score and returns its R1 timeline from Verovio's own timemap and MEI.</summary>
    public ScoreTimeline LoadTimeline(string musicXml)
    {
        LoadData(StaffCountsUpFront(musicXml));
        return ScoreTimeline.Parse(RenderToTimemap(), GetMei(), GetMidiPitch, musicXml);
    }

    /// <summary>
    /// Verovio fixes a part's staff count at its first &lt;staves&gt; and aborts the process when a later measure uses
    /// another staff ("Staff 2 cannot be found"). R8.1 counts a part by its largest &lt;staves&gt;, so declare that up front.
    /// Only the copy given to Verovio changes; the timeline still reads the original.
    /// </summary>
    public static string StaffCountsUpFront(string musicXml)
    {
        System.Xml.Linq.XDocument doc;
        try
        {
            using var reader = System.Xml.XmlReader.Create(new StringReader(musicXml), new System.Xml.XmlReaderSettings { DtdProcessing = System.Xml.DtdProcessing.Ignore, XmlResolver = null });
            doc = System.Xml.Linq.XDocument.Load(reader, System.Xml.Linq.LoadOptions.PreserveWhitespace);
        }
        catch (System.Xml.XmlException)
        {
            return musicXml;
        }

        var changed = false;
        // By local name, as PerformanceScore reads it, so a default namespace is covered too.
        foreach (var part in doc.Descendants().Where(e => e.Name.LocalName == "part"))
        {
            var staves = part.Descendants().Where(e => e.Name.LocalName == "staves").ToList();
            var max = staves.Select(e => int.TryParse(e.Value.Trim(), out var n) ? n : 0).DefaultIfEmpty(0).Max();
            var text = max.ToString(System.Globalization.CultureInfo.InvariantCulture);
            foreach (var e in staves.Where(e => e.Value.Trim() != text))
            {
                e.Value = text;
                changed = true;
            }
        }

        return changed ? doc.Declaration + doc.ToString(System.Xml.Linq.SaveOptions.DisableFormatting) : musicXml;
    }

    private string Log() => Str(Native.GetLog(Handle));

    private IntPtr Handle => _tk != IntPtr.Zero ? _tk : throw new ObjectDisposedException(nameof(VerovioToolkit));

    private static string Str(IntPtr p) => Marshal.PtrToStringUTF8(p) ?? "";

    public void Dispose()
    {
        if (_tk == IntPtr.Zero)
        {
            return;
        }

        Native.Destructor(_tk);
        _tk = IntPtr.Zero;
    }

    private static partial class Native
    {
        [LibraryImport(Lib, EntryPoint = "vrvToolkit_constructorResourcePath", StringMarshalling = StringMarshalling.Utf8)]
        public static partial IntPtr ConstructorResourcePath(string resourcePath);

        [LibraryImport(Lib, EntryPoint = "vrvToolkit_destructor")]
        public static partial void Destructor(IntPtr tk);

        [LibraryImport(Lib, EntryPoint = "vrvToolkit_getVersion")]
        public static partial IntPtr GetVersion(IntPtr tk);

        [LibraryImport(Lib, EntryPoint = "vrvToolkit_getLog")]
        public static partial IntPtr GetLog(IntPtr tk);

        [LibraryImport(Lib, EntryPoint = "vrvToolkit_setOptions", StringMarshalling = StringMarshalling.Utf8)]
        [return: MarshalAs(UnmanagedType.U1)]
        public static partial bool SetOptions(IntPtr tk, string options);

        [LibraryImport(Lib, EntryPoint = "vrvToolkit_loadData", StringMarshalling = StringMarshalling.Utf8)]
        [return: MarshalAs(UnmanagedType.U1)]
        public static partial bool LoadData(IntPtr tk, string data);

        [LibraryImport(Lib, EntryPoint = "vrvToolkit_getPageCount")]
        public static partial int GetPageCount(IntPtr tk);

        [LibraryImport(Lib, EntryPoint = "vrvToolkit_renderToSVG")]
        public static partial IntPtr RenderToSvg(IntPtr tk, int page, [MarshalAs(UnmanagedType.U1)] bool xmlDeclaration);

        [LibraryImport(Lib, EntryPoint = "vrvToolkit_renderToTimemap", StringMarshalling = StringMarshalling.Utf8)]
        public static partial IntPtr RenderToTimemap(IntPtr tk, string options);

        [LibraryImport(Lib, EntryPoint = "vrvToolkit_getMEI", StringMarshalling = StringMarshalling.Utf8)]
        public static partial IntPtr GetMei(IntPtr tk, string options);

        [LibraryImport(Lib, EntryPoint = "vrvToolkit_getMIDIValuesForElement", StringMarshalling = StringMarshalling.Utf8)]
        public static partial IntPtr GetMidiValuesForElement(IntPtr tk, string id);

        [LibraryImport(Lib, EntryPoint = "vrvToolkit_getPageWithElement", StringMarshalling = StringMarshalling.Utf8)]
        public static partial int GetPageWithElement(IntPtr tk, string id);
    }
}
