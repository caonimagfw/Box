package com.github.tvbox.osc.server;

import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;

import java.io.IOException;
import java.io.StringReader;
import java.io.StringWriter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamResult;

import okhttp3.HttpUrl;

final class DashManifestRewriter {
    private static final String DASH_NS = "urn:mpeg:dash:schema:mpd:2011";
    private static final int MAX_BASE_URLS = 16;
    private static final int MAX_URL_LENGTH = 8192;
    private static final String SEGMENT_FILE = "/segment.m4s";
    private static final Pattern TOKEN = Pattern.compile("\\$(RepresentationID|(?:Number|Bandwidth|Time)(?:%0[1-9][0-9]?d)?)\\$");

    interface Mapper {
        String url(List<HttpUrl> urls) throws IOException;
        String template(Template template) throws IOException;
    }

    private DashManifestRewriter() {
    }

    static String rewrite(String xml, HttpUrl base, Mapper mapper) throws IOException {
        if (xml.contains("<!DOCTYPE")) throw unsupported("document type");
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setNamespaceAware(true);
            factory.setExpandEntityReferences(false);
            DocumentBuilder parser = factory.newDocumentBuilder();
            parser.setEntityResolver((publicId, systemId) -> { throw new SAXException("External DASH entity"); });
            Element root = parser.parse(new InputSource(new StringReader(xml))).getDocumentElement();
            if (!"MPD".equals(root.getLocalName())) throw unsupported("root element");
            validateTree(root, 0);
            List<HttpUrl> manifestUrl = Collections.singletonList(base);
            for (Element child : children(root)) {
                if ("Location".equals(child.getLocalName()) || "UTCTiming".equals(child.getLocalName())) {
                    rewriteReferences(child, manifestUrl, mapper);
                }
            }
            rewriteHierarchy(root, manifestUrl, null, null, mapper, new ExpansionBudget());
            StringWriter result = new StringWriter();
            TransformerFactory.newInstance().newTransformer().transform(new DOMSource(root), new StreamResult(result));
            return result.toString();
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException("Invalid DASH manifest", e);
        }
    }

    private static void validateElement(Element element) throws IOException {
        String namespace = element.getNamespaceURI();
        if (namespace != null && !DASH_NS.equals(namespace)) throw unsupported("extension element");
        for (int i = 0; i < element.getAttributes().getLength(); i++) {
            Node attr = element.getAttributes().item(i);
            if ("http://www.w3.org/1999/xlink".equals(attr.getNamespaceURI()) || "xml:base".equals(attr.getNodeName())) {
                throw unsupported(attr.getNodeName());
            }
        }
    }

    private static void validateTree(Element element, int depth) throws IOException {
        if (depth > 48) throw unsupported("nesting depth");
        validateElement(element);
        String name = element.getLocalName();
        if ("PatchLocation".equals(name) || "ContentSteering".equals(name)) throw unsupported(name);
        if ("ContentProtection".equals(name)) {
            String scheme = element.getAttribute("schemeIdUri");
            if (!"urn:mpeg:dash:mp4protection:2011".equalsIgnoreCase(scheme) || !children(element).isEmpty()) {
                throw unsupported("native player has no DRM license session");
            }
        }
        for (Element child : children(element)) validateTree(child, depth + 1);
    }

    private static List<Element> children(Element element) {
        List<Element> children = new ArrayList<>();
        for (Node node = element.getFirstChild(); node != null; node = node.getNextSibling()) {
            if (node instanceof Element) children.add((Element) node);
        }
        return children;
    }

    private static void rewriteHierarchy(Element element, List<HttpUrl> bases, Element addressing,
                                         Element primaryBase, Mapper mapper, ExpansionBudget budget) throws IOException {
        List<Element> nested = new ArrayList<>();
        List<Element> localBases = new ArrayList<>();
        Element localAddressing = null;
        for (Element child : children(element)) {
            switch (child.getLocalName()) {
                case "BaseURL":
                    localBases.add(child);
                    break;
                case "SegmentBase":
                case "SegmentList":
                case "SegmentTemplate":
                    if (localAddressing != null) throw unsupported("multiple segment addressing modes");
                    localAddressing = child;
                    break;
                case "Period":
                case "AdaptationSet":
                case "Representation":
                    nested.add(child);
                    break;
                default:
                    break;
            }
        }
        if (!localBases.isEmpty()) {
            bases = resolveBases(bases, localBases);
            primaryBase = localBases.get(0);
            for (Element local : localBases) element.removeChild(local);
        }
        if (localAddressing != null) {
            addressing = inheritAddressing(addressing, localAddressing, budget);
            element.removeChild(localAddressing);
        }
        if ("Representation".equals(element.getLocalName())) {
            // Materialize inherited addressing only after this Representation's BaseURL is known.
            if (primaryBase != null) {
                Element local = (Element) primaryBase.cloneNode(false);
                local.removeAttribute("serviceLocation");
                local.setTextContent(mapper.url(bases));
                element.insertBefore(local, element.getFirstChild());
            }
            if (addressing != null) {
                Element segments = budget.copy(addressing);
                rewriteReferences(segments, bases, mapper);
                element.appendChild(segments);
            }
            return;
        }
        for (Element child : nested) rewriteHierarchy(child, bases, addressing, primaryBase, mapper, budget);
    }

    private static List<HttpUrl> resolveBases(List<HttpUrl> parents, List<Element> candidates) throws IOException {
        if (candidates.size() > MAX_BASE_URLS) throw unsupported("too many BaseURL candidates");
        Set<HttpUrl> urls = new LinkedHashSet<>();
        for (HttpUrl parent : parents) {
            for (Element candidate : candidates) {
                urls.add(resolve(parent, candidate.getTextContent().trim()));
                if (urls.size() > MAX_BASE_URLS) throw unsupported("too many inherited BaseURL candidates");
            }
        }
        return new ArrayList<>(urls);
    }

    private static Element inheritAddressing(Element parent, Element child, ExpansionBudget budget) throws IOException {
        if (parent == null || !parent.getLocalName().equals(child.getLocalName())) return child;
        Element merged = budget.copy(child);
        for (int i = 0; i < parent.getAttributes().getLength(); i++) {
            Node attr = parent.getAttributes().item(i);
            if (!merged.hasAttributeNS(attr.getNamespaceURI(), attr.getLocalName())) {
                merged.setAttributeNS(attr.getNamespaceURI(), attr.getNodeName(), attr.getNodeValue());
            }
        }
        Set<String> overridden = new LinkedHashSet<>();
        for (Element own : children(child)) overridden.add(own.getLocalName());
        Node first = merged.getFirstChild();
        for (Element inherited : children(parent)) {
            if (!overridden.contains(inherited.getLocalName())) merged.insertBefore(budget.copy(inherited), first);
        }
        return merged;
    }

    private static void rewriteReferences(Element element, List<HttpUrl> bases, Mapper mapper) throws IOException {
        switch (element.getLocalName()) {
            case "SegmentTemplate":
                for (String name : new String[]{"media", "initialization", "index", "bitstreamSwitching"}) {
                    if (!element.hasAttribute(name)) continue;
                    Template template = new Template(bases, element.getAttribute(name));
                    element.setAttribute(name, template.tokens.isEmpty()
                            ? mapper.url(template.resolve("")) : mapper.template(template));
                }
                break;
            case "SegmentURL":
                rewriteAttribute(element, "media", bases, mapper);
                rewriteAttribute(element, "index", bases, mapper);
                break;
            case "Initialization":
            case "RepresentationIndex":
            case "BitstreamSwitching":
                rewriteAttribute(element, "sourceURL", bases, mapper);
                break;
            case "Location":
                element.setTextContent(mapper.url(resolveAll(bases, element.getTextContent().trim())));
                return;
            case "UTCTiming":
                switch (element.getAttribute("schemeIdUri")) {
                    case "urn:mpeg:dash:utc:direct:2012":
                    case "urn:mpeg:dash:utc:direct:2014":
                        return;
                    case "urn:mpeg:dash:utc:http-head:2014":
                    case "urn:mpeg:dash:utc:http-xsdate:2012":
                    case "urn:mpeg:dash:utc:http-xsdate:2014":
                    case "urn:mpeg:dash:utc:http-iso:2014":
                        rewriteAttribute(element, "value", bases, mapper);
                        return;
                    default:
                        throw unsupported("UTC timing scheme");
                }
            default:
                break;
        }
        for (Element child : children(element)) rewriteReferences(child, bases, mapper);
    }

    private static void rewriteAttribute(Element element, String name, List<HttpUrl> bases, Mapper mapper) throws IOException {
        if (element.hasAttribute(name)) element.setAttribute(name, mapper.url(resolveAll(bases, element.getAttribute(name))));
    }

    private static List<HttpUrl> resolveAll(List<HttpUrl> bases, String reference) throws IOException {
        Set<HttpUrl> urls = new LinkedHashSet<>();
        for (HttpUrl base : bases) urls.add(resolve(base, reference));
        return new ArrayList<>(urls);
    }

    private static final class ExpansionBudget {
        private int remaining = 8 * 1024 * 1024;

        Element copy(Element element) throws IOException {
            charge(element);
            return (Element) element.cloneNode(true);
        }

        private void charge(Node node) throws IOException {
            String value = node.getNodeValue();
            remaining -= 32 + node.getNodeName().length() + (value == null ? 0 : value.length());
            if (remaining < 0) throw unsupported("expanded segment addressing too large");
            if (node.hasAttributes()) {
                for (int i = 0; i < node.getAttributes().getLength(); i++) charge(node.getAttributes().item(i));
            }
            for (Node child = node.getFirstChild(); child != null; child = child.getNextSibling()) charge(child);
        }
    }

    private static HttpUrl resolve(HttpUrl base, String reference) throws IOException {
        if (reference.length() > MAX_URL_LENGTH) throw unsupported("resource URL length");
        HttpUrl url = base.resolve(reference);
        if (url == null || !url.username().isEmpty() || !url.password().isEmpty()) throw unsupported("resource URL");
        if (url.toString().length() > MAX_URL_LENGTH) throw unsupported("resource URL length");
        return url;
    }

    private static IOException unsupported(String feature) {
        return new IOException("Unsupported DASH manifest: " + feature);
    }

    static final class Template {
        final List<String> tokens = new ArrayList<>();
        final List<HttpUrl> bases;
        final String reference;
        private final List<String> literals = new ArrayList<>();
        private final Pattern values;
        private final List<HttpUrl> samples;

        Template(List<HttpUrl> bases, String reference) throws IOException {
            if (reference.length() > MAX_URL_LENGTH) throw unsupported("segment template length");
            this.bases = bases;
            this.reference = reference;
            StringBuilder literal = new StringBuilder();
            StringBuilder pattern = new StringBuilder();
            for (int i = 0; i < reference.length();) {
                if (reference.charAt(i) != '$') {
                    literal.append(reference.charAt(i++));
                } else if (reference.startsWith("$$", i)) {
                    literal.append('$');
                    i += 2;
                } else {
                    Matcher token = TOKEN.matcher(reference).region(i, reference.length());
                    if (!token.lookingAt() || tokens.size() == 16) throw unsupported("segment template token");
                    literals.add(literal.toString());
                    literal.setLength(0);
                    tokens.add(token.group());
                    pattern.append("RepresentationID".equals(token.group(1))
                            ? "/([a-zA-Z0-9_.-]{1,128})" : "/([0-9]{1,99})");
                    i = token.end();
                }
            }
            literals.add(literal.toString());
            values = Pattern.compile(pattern.toString());
            StringBuilder example = new StringBuilder();
            for (int i = 0; i < tokens.size(); i++) example.append(literals.get(i)).append('1');
            String sample = example.append(literal).toString();
            samples = new ArrayList<>(bases.size());
            for (HttpUrl base : bases) samples.add(DashManifestRewriter.resolve(base, sample));
        }

        String path() {
            StringBuilder path = new StringBuilder("segments");
            for (String token : tokens) path.append('/').append(token);
            return path.append(SEGMENT_FILE).toString();
        }

        List<HttpUrl> resolveRequestPath(String path) throws IOException {
            if (!path.startsWith("segments/") || !path.endsWith(SEGMENT_FILE)) {
                throw unsupported("segment template path");
            }
            return resolve(path.substring("segments".length(), path.length() - SEGMENT_FILE.length()));
        }

        private List<HttpUrl> resolve(String path) throws IOException {
            Matcher match = values.matcher(path);
            if (!match.matches()) throw unsupported("segment template value");
            StringBuilder ref = new StringBuilder();
            for (int i = 0; i < tokens.size(); i++) {
                String value = match.group(i + 1);
                if (".".equals(value) || "..".equals(value)) throw unsupported("segment template value");
                ref.append(literals.get(i)).append(value);
            }
            String expanded = ref.append(literals.get(tokens.size())).toString();
            Set<HttpUrl> urls = new LinkedHashSet<>();
            for (int i = 0; i < bases.size(); i++) {
                HttpUrl url = DashManifestRewriter.resolve(bases.get(i), expanded);
                HttpUrl sample = samples.get(i);
                if (!sample.scheme().equals(url.scheme()) || !sample.host().equals(url.host()) || sample.port() != url.port()) {
                    throw unsupported("segment template origin");
                }
                urls.add(url);
            }
            return new ArrayList<>(urls);
        }
    }
}
