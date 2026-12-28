package dev.kestrel.datatools.web

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.Charset
import kotlin.time.Duration.Companion.seconds
import kotlin.time.measureTime

class ReadableTextTest {
    private fun read(html: String, address: String = "https://news.example.com/today"): ReadablePage =
        ReadableText.ofHtml(html.encodeToByteArray(), Charsets.UTF_8, address)

    private fun body(html: String): String = read("<html><body>$html</body></html>").text

    @Test
    fun anArticleGivesItsTitleItsHeadingsAndItsParagraphs() {
        val page = read(
            """
            <!doctype html><html><head><title> The  river
            rises </title><style>p { color: red }</style></head><body>
            <header>Example News</header><nav><a href="/sport">Sport</a></nav>
            <article><h1>The river <em>rises</em></h1><p>It rose by
              two&nbsp;metres.<br>Boats stay&shy;ed in.</p><h2>What next</h2><div>More <b>rain</b>.</div>
              <article>A comment</article></article>
            <aside>Read more</aside><footer>About us</footer><script>track()</script></body></html>
            """.trimIndent(),
        )

        assertEquals("The river rises", page.title)
        assertEquals("# The river rises\nIt rose by two metres.\nBoats stayed in.\n## What next\nMore rain.\nA comment", page.text)
        assertTrue(page.hasScripts)
    }

    @Test
    fun aListKeepsItsBulletsItsNumbersAndItsNesting() {
        assertEquals(
            "Buy:\n- Fruit\n  - Apples\n  - Pears\n- Bread\n1. Mix\n2. Bake",
            body("Buy:<ul><li>Fruit<ul><li><p>Apples</p></li><li>Pears</li></ul></li><li>Bread</li><li></li></ul><ol><li>Mix<li>Bake</ol>"),
        )
    }

    @Test
    fun aTableGivesALineForEachRowAndKeepsItsColumns() {
        assertEquals(
            "Prices\n| 2024 | 2025\nTea | 1 | 2 or 3\nMilk |  | 4",
            body(
                "<table><caption>Prices</caption><tr><th></th><th>2024</th><th>2025</th></tr>" +
                    "<tr><td>Tea</td><td>1</td><td><p>2</p><p>or 3</p></td></tr><tr><td>Milk</td><td></td><td>4</td></tr><tr><td></td><td></td></tr></table>",
            ),
        )
    }

    @Test
    fun aTableThatOnlyLaysThePageOutGivesItsPartsAsLines() {
        assertEquals(
            "# News\nRain falls.\nIt pours.\nSide",
            body("<table><tr><td><h1>News</h1><p>Rain falls.</p><p>It pours.</p><table><tr><td></td></tr></table></td><td>Side</td></tr></table>"),
        )
    }

    @Test
    fun preformattedTextKeepsItsLinesAndSpaces() {
        assertEquals("Run:\nif x:\n    y  = 1", body("<p>Run:</p><pre>if x:\n    y  = 1\n</pre>"))
    }

    @Test
    fun mainComesBeforeAnArticleAndOneOfSeveralArticlesIsNotThePage() {
        assertEquals("Main text", body("<article>Teaser</article><div role=main>Main text</div>"))
        assertEquals("Shown", body("<main hidden>Old</main><main>Shown</main>"))
        assertEquals("Top\nFirst\nSecond", body("<h6 hidden>x</h6><div>Top</div><article>First</article><article>Second</article>"))
    }

    @Test
    fun aPageWithoutMainOrArticleOrWithAnEmptyOneGivesItsBody() {
        assertEquals("Opening hours\nFrom 9 to 5", body("<div>Opening hours</div><div>From 9 to 5</div>"))
        assertEquals("Opening hours", body("<div>Opening hours</div><main></main>"))
        assertEquals("Opening hours", body("<div>Opening hours</div><main><p hidden>Closed</p></main>"))
    }

    @Test
    fun hiddenTextNavigationAndFormFieldsAreLeftOut() {
        assertEquals(
            "Shown\nAlso shown",
            body(
                "<p>Shown</p><p hidden>a</p><div style='color:red; DISPLAY : none'><p>b</p></div><span style='visibility:hidden'>c</span>" +
                    "<template>d</template><noscript>e</noscript><style>f</style><script>g</script><!-- h --><nav>i</nav>" +
                    "<div role=navigation>j</div><dialog>k</dialog><svg><text>l</text></svg><iframe>m</iframe>" +
                    "<form><label>n</label><input value=o><textarea>p</textarea><select><option>q</select><button>r</button><p>Also shown</p></form>",
            ),
        )
    }

    @Test
    fun linksAreTheFirstThirtyHttpsAddressesOfTheContent() {
        val many = (1..40).joinToString("") { "<a href='/n$it'>News $it</a> " }
        val page = read(
            "<nav><a href='/nav'>Menu</a></nav><main><a href='#top'>Top</a><a href='http://plain.example.com/'>Plain</a><a href='mailto:x@example.com'>Mail</a>" +
                "<a href='/a?b=c#d'>The <b>first</b></a><a href='/a?b=c'>Again</a><a href='/empty'></a><a href='https://other.example.com/x'>Other</a>$many</main>",
        )

        assertEquals(30, page.links.size)
        assertEquals(
            listOf(
                PageLink("The first", "https://news.example.com/a?b=c"),
                PageLink("Other", "https://other.example.com/x"),
                PageLink("News 1", "https://news.example.com/n1"),
            ),
            page.links.take(3),
        )
    }

    // The first link to an address may hold a text that no reader sees.
    @Test
    fun aLinksLabelIsOnlyWhatThePageShows() {
        val page = read(
            "<a href=/tickets><span hidden>Tickets Sold out</span></a><a href=/tickets>Tickets <b style='display:none'>not </b>Available</a>" +
                "<a href=/gone><span hidden>Gone</span></a><a href=/card><div>Rain</div><div>All&shy; day</div></a><a hidden href=/a>A</a>",
        )

        assertEquals(
            listOf(PageLink("Tickets Available", "https://news.example.com/tickets"), PageLink("Rain All day", "https://news.example.com/card")),
            page.links,
        )
    }

    @Test
    fun theTitleIsTheFirstOneThatThePageShows() {
        assertEquals("Open today", read("<head><template><title>Closed</title></template><title>Open to&shy;day</title></head><p>x").title)
        assertEquals("", read("<head><title hidden>Closed</title></head><p>x").title)
    }

    @Test
    fun hiddenPartsOfATableAndTextsOfImagesAreLeftOut() {
        assertEquals(
            "Prices\nTea | 2",
            body(
                "<table><caption>Prices<i hidden> of 1999</i></caption><tr><td>Tea<span hidden> sold out</span></td><td hidden>0</td>" +
                    "<td>2<img alt='euros' title='dollars'></td></tr></table>",
            ),
        )
    }

    @Test
    fun cyrillicAndWindows1250PagesAreReadInTheirOwnCharset() {
        val serbian = "Čačak, Šabac i Žabalj"
        val cyrillic = "Чачак, Шабац и Жабаљ"
        fun page(text: String, charset: String, meta: String = "") = "<html><head>$meta</head><body><p>$text</p></body></html>".toByteArray(Charset.forName(charset))
        fun text(body: ByteArray, charset: Charset?) = ReadableText.ofHtml(body, charset, "https://news.example.com/").text

        assertEquals(serbian, text(page(serbian, "windows-1250"), Charset.forName("windows-1250")))
        assertEquals(serbian, text(page(serbian, "windows-1250", "<meta charset=windows-1250>"), null))
        assertEquals(cyrillic, text(page(cyrillic, "windows-1251", "<meta http-equiv=Content-Type content='text/html; charset=windows-1251'>"), null))
        assertEquals(cyrillic, text(page(cyrillic, "UTF-8"), null))
    }

    @Test
    fun plainTextIsGivenAsItIs() {
        assertEquals("{\n  \"a\": \"<b>\"\n}", ReadableText.ofText("\uFEFF{\n  \"a\": \"<b>\"\n}".encodeToByteArray(), null).text)
        assertEquals("Žabalj", ReadableText.ofText("Žabalj".toByteArray(Charset.forName("windows-1250")), Charset.forName("windows-1250")).text)
    }

    @Test
    fun onlyAScriptThatCanWriteTextCounts() {
        assertTrue(read("<div id=app></div><script src=app.js></script>").hasScripts)
        assertFalse(read("<p>x</p><script type='application/ld+json'>{}</script>").hasScripts)
    }

    @Test
    fun twoMegabytesOfNestedTagsAreReadInTime() {
        for (tag in listOf("<div>", "<b>", "<ul><li>x", "<table><tr><td>x", "<a href=/x>y", "<article>", "<p hidden>")) {
            val html = "<p>Start</p>" + tag.repeat(2_000_000 / tag.length)
            var text = ""

            val time = measureTime { text = body(html) }

            assertTrue("$tag took $time", time < 10.seconds)
            assertTrue(tag, text.startsWith("Start"))
        }
    }
}
