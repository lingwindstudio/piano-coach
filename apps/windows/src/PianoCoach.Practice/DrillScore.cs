using System.Globalization;
using System.Text;

namespace PianoCoach.Practice;

/// <summary>
/// The MusicXML of one drill prompt (docs/ux.md "Note reading drill"): one staff with a single clef and one whole note or
/// chord, no time signature and no bar line, for Verovio to engrave. The notes are <see cref="NoteId"/>(0), (1)… low to high.
/// </summary>
public static class DrillScore
{
    public static string NoteId(int index) => "drill-n" + index.ToString(CultureInfo.InvariantCulture);

    public static string MusicXml(DrillPrompt prompt)
    {
        ArgumentNullException.ThrowIfNull(prompt);
        var (sign, line) = prompt.Clef switch
        {
            Clef.Treble => ("G", 2),
            Clef.Bass => ("F", 4),
            _ => throw new ArgumentException("Only a prompt on a clef is engraved.", nameof(prompt)),
        };
        var notes = new StringBuilder();
        var i = 0;
        foreach (var n in prompt.Notes.OrderBy(n => n.Midi))
        {
            notes.Append(CultureInfo.InvariantCulture, $"<note id=\"{NoteId(i)}\">");
            if (i > 0)
            {
                notes.Append("<chord/>");
            }

            notes.Append(CultureInfo.InvariantCulture, $"<pitch><step>{n.Step}</step>{(n.Alter != 0 ? $"<alter>{n.Alter}</alter>" : "")}<octave>{n.Octave}</octave></pitch>");
            notes.Append("<duration>4</duration><type>whole</type>");
            if (n.Alter != 0)
            {
                notes.Append(n.Alter > 0 ? "<accidental>sharp</accidental>" : "<accidental>flat</accidental>");
            }

            notes.Append("</note>");
            i++;
        }

        return $"""
            <?xml version="1.0" encoding="UTF-8"?>
            <score-partwise version="4.0">
              <part-list><score-part id="P1"><part-name print-object="no">Drill</part-name></score-part></part-list>
              <part id="P1">
                <measure number="1">
                  <attributes>
                    <divisions>1</divisions>
                    <key><fifths>0</fifths></key>
                    <clef><sign>{sign}</sign><line>{line}</line></clef>
                  </attributes>
                  {notes}
                  <barline location="right"><bar-style>none</bar-style></barline>
                </measure>
              </part>
            </score-partwise>
            """;
    }
}
