package pianocoach.score

import org.junit.Assert.assertEquals
import org.junit.Test
import pianocoach.score.ExpectedEventBuilder.MarkKind
import pianocoach.score.ExpectedEventBuilder.MeiMark

class MeiMarksTest {
    @Test
    fun pianoPedalsDynamicsHairpinsArticulationsAndMetersAreRead() {
        val mei =
            ExpectedEventBuilder.parseMei(
                """
                <mei xmlns="http://www.music-encoding.org/ns/mei"><music><body><mdiv><score>
                <scoreDef meter.unit="4"><staffGrp><staffDef n="1"/><staffGrp><staffDef n="2"/><staffDef n="3"/></staffGrp></staffGrp></scoreDef>
                <section>
                <measure xml:id="m1" n="1">
                  <staff n="1"><layer><note xml:id="v"/></layer></staff>
                  <staff n="2"><layer>
                    <note xml:id="a"><artic artic="stacc"/></note>
                    <chord xml:id="c"><note xml:id="c1"/><note xml:id="c2"/><artic artic="acc"/></chord>
                    <note xml:id="b" artic="ten marc"/>
                  </layer></staff>
                  <staff n="3"><layer><note xml:id="l"/></layer></staff>
                  <dynam staff="1" tstamp="1">ff</dynam>
                  <pedal staff="1" tstamp="1" dir="down"/>
                  <dynam staff="2" tstamp="1" val="54.4">p  espressivo</dynam>
                  <hairpin staff="2" tstamp="2" tstamp2="1m+1.5" form="cres"/>
                  <pedal staff="3" tstamp="1" dir="down"/>
                  <pedal staff="3" startid="#l" dir="bounce"/>
                </measure>
                <scoreDef><staffGrp><staffDef n="2"><meterSig count="6" unit="8"/></staffDef></staffGrp></scoreDef>
                <measure xml:id="m2" n="2">
                  <staff n="2"><layer><note xml:id="d"/></layer></staff>
                  <pedal staff="3" tstamp="4.5" dir="up"/>
                  <hairpin staff="2" startid="#d" endid="#d" form="dim"/>
                  <hairpin staff="2" tstamp="1" tstamp2="0m+2" form="niente"/>
                </measure>
                </section></score></mdiv></body></music></mei>
                """.trimIndent(),
            )
        // The marks of the other part's staff 1 are not the piano's.
        assertEquals(
            listOf(
                MeiMark(MarkKind.DYNAMIC, "m1", tstamp = 1.0, text = "p  espressivo", velocity = 54),
                MeiMark(MarkKind.CRESCENDO, "m1", tstamp = 2.0, tstamp2 = "1m+1.5"),
                MeiMark(MarkKind.PEDAL_DOWN, "m1", tstamp = 1.0),
                MeiMark(MarkKind.PEDAL_CHANGE, "m1", startId = "l"),
                MeiMark(MarkKind.PEDAL_UP, "m2", tstamp = 4.5),
                MeiMark(MarkKind.DIMINUENDO, "m2", startId = "d", endId = "d"),
            ),
            mei.marks,
        )
        assertEquals(mapOf("m1" to 4, "m2" to 8), mei.meterUnits)
        assertEquals(
            mapOf("a" to setOf("stacc"), "c1" to setOf("acc"), "c2" to setOf("acc"), "b" to setOf("ten", "marc")),
            mei.articulations,
        )
    }
}
