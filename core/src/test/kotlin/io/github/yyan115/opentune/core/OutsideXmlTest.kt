package io.github.yyan115.opentune.core

import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.xml.sax.SAXException

class OutsideXmlTest {
    private val limit = OutsideXml.MAX_DEPTH

    private fun nested(depth: Int, inner: String = "") =
        "<a>".repeat(depth) + inner + "</a>".repeat(depth)

    private fun refused(text: String) {
        assertThrows(SAXException::class.java) { OutsideXml.requireShallow(text) }
    }

    @Test fun aTextAtTheLimitPassesAndOneDeeperIsRefused() {
        OutsideXml.requireShallow(nested(limit))
        refused(nested(limit + 1))
        OutsideXml.requireShallow("<?xml version=\"1.0\"?>" + nested(limit))
        refused("<?xml version=\"1.0\"?>" + nested(limit + 1))
    }

    @Test fun aTextThatHasNoEndIsLeftToTheParser() {
        OutsideXml.requireShallow("<a>".repeat(limit))
        refused("<a>".repeat(200_000))
        OutsideXml.requireShallow("<a><b")
        OutsideXml.requireShallow("<a><!-- ")
        OutsideXml.requireShallow("<a b=\"")
    }

    @Test fun anElementWithoutContentAndClosedElementsDoNotCount() {
        OutsideXml.requireShallow("<a/>".repeat(100_000))
        OutsideXml.requireShallow("<a></a>".repeat(100_000))
        OutsideXml.requireShallow("<a b=\"1\" />".repeat(100_000))
        OutsideXml.requireShallow("<a>".repeat(limit) + "<b/>" + "</a>".repeat(limit))
        refused("<a>".repeat(limit) + "<b>" + "</b></a>".repeat(limit))
        OutsideXml.requireShallow("</a></a></a>" + nested(limit))
    }

    @Test fun tagsInsideCommentsDeclarationsAndTextDoNotCount() {
        OutsideXml.requireShallow("<a><!--" + "<b>".repeat(10_000) + "--></a>")
        OutsideXml.requireShallow("<a><![CDATA[" + "<b>".repeat(10_000) + "]]></a>")
        OutsideXml.requireShallow("<a><?target " + "<b>".repeat(10_000) + "?></a>")
        OutsideXml.requireShallow("<a>x > y</a>")
    }

    @Test fun aQuotedValueMayHoldTheSignThatClosesATag() {
        val tag = "<a b=\"/>\" c='>'>"
        OutsideXml.requireShallow(tag.repeat(limit) + "</a>".repeat(limit))
        // The tag is not closed by the sign in the value, so it is no empty element.
        refused(tag.repeat(limit + 1))
        OutsideXml.requireShallow("<a b=\"x\"/>".repeat(100_000))
    }

    @Test fun aDeclarationIsRefused() {
        refused("<!DOCTYPE a [<!ENTITY b \"c\">]><a/>")
        refused("<a><!ELEMENT b ANY></a>")
    }

    @Test fun aTextOfFiveMegabytesIsCheckedFast() {
        val entry = "<S t=\"1\" d=\"96000\"><!-- <b> --></S>"
        val text = "<MPD><Period><AdaptationSet>" + entry.repeat(5_000_000 / entry.length) +
            "</AdaptationSet></Period></MPD>"

        // The fastest of several runs tells the time of the check. The others also hold what else
        // the machine did.
        fun fastest(work: () -> Unit) = (1..6).minOf {
            val before = System.nanoTime()
            work()
            (System.nanoTime() - before) / 1_000_000
        }
        val millis = fastest { OutsideXml.requireShallow(text) }
        assertTrue("One check of 5 MB took $millis ms", millis < 100)
        val open = "<a>".repeat(1_600_000)
        val refusal = fastest { refused(open) }
        assertTrue("A refusal took $refusal ms", refusal < 100)
    }
}
