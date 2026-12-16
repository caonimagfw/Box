package com.github.tvbox.osc.server;

import org.junit.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import okhttp3.HttpUrl;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class DashManifestRewriterTest {
    private final HttpUrl manifest = HttpUrl.get("https://example.test/live/manifest.mpd");
    private final List<List<HttpUrl>> urls = new ArrayList<>();
    private final List<DashManifestRewriter.Template> templates = new ArrayList<>();
    private final DashManifestRewriter.Mapper mapper = new DashManifestRewriter.Mapper() {
        @Override public String url(List<HttpUrl> url) {
            urls.add(url);
            return "http://127.0.0.1/resource/" + urls.size();
        }

        @Override public String template(DashManifestRewriter.Template template) {
            templates.add(template);
            return "http://127.0.0.1/template/" + template.path();
        }
    };

    @Test public void rewritesInheritedBaseAndPreservesTemplateTokensAndRanges() throws IOException {
        String result = DashManifestRewriter.rewrite("<MPD xmlns=\"urn:mpeg:dash:schema:mpd:2011\">"
                + "<BaseURL>../cdn/</BaseURL><Period><AdaptationSet><SegmentTemplate"
                + " media=\"$RepresentationID$/part-$Number%05d$.m4s?ts=$Time$\" initialization=\"init.mp4\"/>"
                + "<Representation id=\"audio\"/></AdaptationSet><AdaptationSet><Representation>"
                + "<BaseURL>video.mp4</BaseURL><SegmentBase indexRange=\"100-200\"><Initialization"
                + " range=\"0-99\"/></SegmentBase></Representation></AdaptationSet></Period></MPD>", manifest, mapper);
        assertTrue(result.contains("segments/$RepresentationID$/$Number%05d$/$Time$/segment.m4s"));
        assertTrue(result.contains("indexRange=\"100-200\""));
        assertFalse(result.contains("example.test"));
        assertEquals(Collections.singletonList(HttpUrl.get("https://example.test/cdn/audio/part-00012.m4s?ts=123")),
                templates.get(0).resolveRequestPath("segments/audio/00012/123/segment.m4s"));
        assertTrue(urls.contains(Collections.singletonList(HttpUrl.get("https://example.test/cdn/init.mp4"))));
        assertTrue(urls.contains(Collections.singletonList(HttpUrl.get("https://example.test/cdn/video.mp4"))));
    }

    @Test(expected = IOException.class) public void rejectsDocumentTypes() throws IOException {
        DashManifestRewriter.rewrite("<!DOCTYPE MPD><MPD/>", manifest, mapper);
    }

    @Test(expected = IOException.class) public void rejectsDynamicTemplateOrigins() throws IOException {
        DashManifestRewriter.Template template = new DashManifestRewriter.Template(Collections.singletonList(manifest),
                "https://$RepresentationID$.example.test/segment.m4s");
        template.resolveRequestPath("segments/different/segment.m4s");
    }

    @Test public void expandsInheritedTemplatesAgainstEachRepresentationAndCdn() throws IOException {
        String result = DashManifestRewriter.rewrite("<MPD><BaseURL>https://a.test/live/</BaseURL>"
                + "<BaseURL>https://b.test/live/</BaseURL><Period><AdaptationSet>"
                + "<SegmentTemplate initialization=\"init.mp4\" media=\"$Number$.m4s\" timescale=\"1000\"/>"
                + "<Representation><BaseURL>video/</BaseURL><SegmentTemplate startNumber=\"3\"/>"
                + "</Representation></AdaptationSet></Period></MPD>", manifest, mapper);
        assertTrue(result.contains("timescale=\"1000\""));
        assertTrue(result.contains("startNumber=\"3\""));
        assertFalse(result.contains("https://a.test"));
        assertEquals(Arrays.asList(HttpUrl.get("https://a.test/live/video/3.m4s"),
                        HttpUrl.get("https://b.test/live/video/3.m4s")),
                templates.get(0).resolveRequestPath("segments/3/segment.m4s"));
        assertTrue(urls.contains(Arrays.asList(HttpUrl.get("https://a.test/live/video/init.mp4"),
                HttpUrl.get("https://b.test/live/video/init.mp4"))));
    }

    @Test public void preservesInheritedSegmentListOrderAndGenericProtectionMetadata() throws IOException {
        String result = DashManifestRewriter.rewrite("<MPD xmlns:cenc=\"urn:mpeg:cenc:2013\"><Period><AdaptationSet>"
                + "<ContentProtection schemeIdUri=\"urn:mpeg:dash:mp4protection:2011\" value=\"cenc\" cenc:default_KID=\"key\"/>"
                + "<SegmentList><SegmentURL media=\"first.m4s\"/><SegmentURL media=\"second.m4s\"/></SegmentList>"
                + "<Representation><BaseURL>video/</BaseURL><SegmentList duration=\"20\"/></Representation>"
                + "</AdaptationSet></Period></MPD>", manifest, mapper);
        assertTrue(result.contains("cenc:default_KID=\"key\""));
        assertEquals(HttpUrl.get("https://example.test/live/video/first.m4s"), urls.get(1).get(0));
        assertEquals(HttpUrl.get("https://example.test/live/video/second.m4s"), urls.get(2).get(0));
    }

    @Test public void proxiesHttpUtcTiming() throws IOException {
        String result = DashManifestRewriter.rewrite("<MPD><UTCTiming schemeIdUri=\"urn:mpeg:dash:utc:http-head:2014\""
                + " value=\"https://clock.test/now\"/></MPD>", manifest, mapper);
        assertFalse(result.contains("https://clock.test"));
        assertEquals(HttpUrl.get("https://clock.test/now"), urls.get(0).get(0));
    }

    @Test public void resolvesManifestRefreshAgainstManifestRatherThanTheMediaCdn() throws IOException {
        DashManifestRewriter.rewrite("<MPD><BaseURL>https://cdn.test/video/</BaseURL>"
                + "<Location>refresh.mpd</Location></MPD>", manifest, mapper);
        assertEquals(HttpUrl.get("https://example.test/live/refresh.mpd"), urls.get(0).get(0));
    }

    @Test(expected = IOException.class) public void rejectsDrmWithoutLicenseSession() throws IOException {
        DashManifestRewriter.rewrite("<MPD><Period><AdaptationSet><ContentProtection"
                + " schemeIdUri=\"urn:uuid:edef8ba9-79d6-4ace-a3c8-27dcd51d21ed\"/>"
                + "</AdaptationSet></Period></MPD>", manifest, mapper);
    }
}
