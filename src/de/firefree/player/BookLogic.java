package de.firefree.player;

import java.io.StringReader;
import java.net.URLDecoder;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import javax.xml.parsers.DocumentBuilderFactory;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.InputSource;

/** EPUB structure (container.xml, OPF spine, NCX/nav table of contents) and the saved reading position. No Android dependencies. */
final class BookLogic {
    private BookLogic() {}

    static final class Opf {
        String title = "";
        String tocHref;                       // resolved path inside the zip; null = none
        boolean tocIsNav;
        final List<String> spine = new ArrayList<>(); // resolved paths in reading order
    }

    private static Document dom(String xml) throws Exception {
        DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
        f.setNamespaceAware(true);
        // XHTML/NCX carry a DOCTYPE with an external DTD: never fetch it (offline, and no external entities from a book file)
        javax.xml.parsers.DocumentBuilder b = f.newDocumentBuilder();
        b.setEntityResolver((p, s) -> new InputSource(new StringReader("")));
        if (xml.startsWith("﻿")) xml = xml.substring(1);
        return b.parse(new InputSource(new StringReader(xml)));
    }

    private static List<Element> all(Document d, String local) {
        NodeList n = d.getElementsByTagNameNS("*", local);
        List<Element> r = new ArrayList<>();
        for (int i = 0; i < n.getLength(); i++) r.add((Element) n.item(i));
        return r;
    }

    /** Path of the OPF inside the zip, from META-INF/container.xml. */
    static String opfPath(String containerXml) throws Exception {
        for (Element e : all(dom(containerXml), "rootfile")) {
            String p = e.getAttribute("full-path");
            if (!p.isEmpty()) return resolve("", dec(p));
        }
        throw new Exception("no rootfile");
    }

    static Opf parseOpf(String xml, String opfDir) throws Exception {
        Document d = dom(xml);
        Opf o = new Opf();
        List<Element> t = all(d, "title");
        if (!t.isEmpty()) o.title = t.get(0).getTextContent().trim();
        Map<String, String> href = new HashMap<>();
        String nav = null;
        for (Element e : all(d, "item")) {
            String h = resolve(opfDir, dec(e.getAttribute("href")));
            href.put(e.getAttribute("id"), h);
            if (nav == null && (" " + e.getAttribute("properties") + " ").contains(" nav ")) nav = h;
        }
        List<Element> sp = all(d, "spine");
        String ncx = sp.isEmpty() ? null : href.get(sp.get(0).getAttribute("toc"));
        if (ncx != null) o.tocHref = ncx;
        else if (nav != null) { o.tocHref = nav; o.tocIsNav = true; }
        for (Element e : all(d, "itemref")) {
            String h = href.get(e.getAttribute("idref"));
            if (h != null) o.spine.add(h);
        }
        return o;
    }

    /** Table of contents as {title, path-without-fragment}; `tocDir` is the folder of the NCX/nav file. */
    static List<String[]> parseToc(String xml, boolean nav, String tocDir) throws Exception {
        Document d = dom(xml);
        List<String[]> r = new ArrayList<>();
        if (!nav) {
            for (Element p : all(d, "navPoint")) {
                Element label = first(p, "text"), c = first(p, "content"); // the own label comes before nested navPoints
                if (label != null && c != null) r.add(entry(label.getTextContent(), c.getAttribute("src"), tocDir));
            }
            return r;
        }
        Element root = null;
        for (Element n : all(d, "nav")) { // the epub:type="toc" one, else the first
            if (root == null) root = n;
            if (isToc(n)) { root = n; break; }
        }
        if (root == null) return r;
        NodeList as = root.getElementsByTagNameNS("*", "a");
        for (int i = 0; i < as.getLength(); i++) {
            Element a = (Element) as.item(i);
            r.add(entry(a.getTextContent(), a.getAttribute("href"), tocDir));
        }
        return r;
    }

    private static boolean isToc(Element n) {
        for (int i = 0; i < n.getAttributes().getLength(); i++) {
            Node a = n.getAttributes().item(i);
            if (a.getNodeName().endsWith("type") && a.getNodeValue().contains("toc")) return true;
        }
        return false;
    }

    private static Element first(Element p, String local) {
        NodeList n = p.getElementsByTagNameNS("*", local);
        return n.getLength() == 0 ? null : (Element) n.item(0);
    }

    private static String[] entry(String title, String href, String dir) {
        int h = href.indexOf('#');
        return new String[] {title.replaceAll("\\s+", " ").trim(), resolve(dir, dec(h < 0 ? href : href.substring(0, h)))};
    }

    private static String dec(String h) {
        try { return URLDecoder.decode(h.replace("+", "%2B"), "UTF-8"); } catch (Exception e) { return h; }
    }

    /** `href` relative to the zip folder `dir`, with "." and ".." removed; never leaves the zip root. */
    static String resolve(String dir, String href) {
        String p = href.startsWith("/") || dir.isEmpty() ? href : dir + "/" + href;
        List<String> out = new ArrayList<>();
        for (String s : p.split("/")) {
            if (s.isEmpty() || s.equals(".")) continue;
            if (s.equals("..")) { if (!out.isEmpty()) out.remove(out.size() - 1); } else out.add(s);
        }
        StringBuilder b = new StringBuilder();
        for (String s : out) b.append(b.length() == 0 ? "" : "/").append(s);
        return b.toString();
    }

    static String dirOf(String path) { int i = path.lastIndexOf('/'); return i < 0 ? "" : path.substring(0, i); }

    /** Saved position "<chapter or page>|<scroll fraction>". */
    static String packPos(int index, float frac) { return index + "|" + frac; }

    /** {index, fraction}; {0, 0} if missing or broken. */
    static float[] unpackPos(String s) {
        try {
            String[] p = s.split("\\|");
            return new float[] {Math.max(0, Integer.parseInt(p[0])), p.length > 1 ? Math.max(0f, Math.min(1f, Float.parseFloat(p[1]))) : 0f};
        } catch (Exception e) { return new float[] {0, 0}; }
    }

    public static void main(String[] a) throws Exception {
        assert "OEBPS/content.opf".equals(opfPath("<?xml version=\"1.0\"?><container xmlns=\"urn:oasis:names:tc:opendocument:xmlns:container\">"
                + "<rootfiles><rootfile full-path=\"OEBPS/content.opf\" media-type=\"application/oebps-package+xml\"/></rootfiles></container>"));
        String opf = "<?xml version=\"1.0\"?><package xmlns=\"http://www.idpf.org/2007/opf\" xmlns:dc=\"http://purl.org/dc/elements/1.1/\">"
                + "<metadata><dc:title> Mein Buch </dc:title></metadata><manifest>"
                + "<item id=\"b\" href=\"text/ch%202.xhtml\" media-type=\"application/xhtml+xml\"/>"
                + "<item id=\"a\" href=\"ch1.xhtml\" media-type=\"application/xhtml+xml\"/>"
                + "<item id=\"c\" href=\"../x/ch3.xhtml\" media-type=\"application/xhtml+xml\"/>"
                + "<item id=\"ncx\" href=\"toc.ncx\" media-type=\"application/x-dtbncx+xml\"/></manifest>"
                + "<spine toc=\"ncx\"><itemref idref=\"a\"/><itemref idref=\"b\"/><itemref idref=\"zz\"/><itemref idref=\"c\"/></spine></package>";
        Opf o = parseOpf(opf, "OEBPS");
        assert o.title.equals("Mein Buch");
        assert o.spine.equals(java.util.Arrays.asList("OEBPS/ch1.xhtml", "OEBPS/text/ch 2.xhtml", "x/ch3.xhtml")) : o.spine;
        assert "OEBPS/toc.ncx".equals(o.tocHref) && !o.tocIsNav;
        String ncx = "<?xml version=\"1.0\"?><!DOCTYPE ncx PUBLIC \"-//NISO//DTD ncx 2005-1//EN\" \"http://www.daisy.org/z3986/2005/ncx-2005-1.dtd\">"
                + "<ncx xmlns=\"http://www.daisy.org/z3986/2005/ncx/\"><navMap><navPoint id=\"1\"><navLabel><text>Kapitel 1</text></navLabel><content src=\"ch1.xhtml#s\"/>"
                + "<navPoint id=\"2\"><navLabel><text>Unter</text></navLabel><content src=\"text/ch%202.xhtml\"/></navPoint></navPoint></navMap></ncx>";
        List<String[]> toc = parseToc(ncx, false, "OEBPS");
        assert toc.size() == 2 && toc.get(0)[0].equals("Kapitel 1") && toc.get(0)[1].equals("OEBPS/ch1.xhtml") && toc.get(1)[1].equals("OEBPS/text/ch 2.xhtml") : toc.size();
        String nav = "<html xmlns=\"http://www.w3.org/1999/xhtml\" xmlns:epub=\"http://www.idpf.org/2007/ops\"><body><nav epub:type=\"landmarks\"><ol><li><a href=\"cover.xhtml\">Cover</a></li></ol></nav>"
                + "<nav epub:type=\"toc\"><ol><li><a href=\"ch1.xhtml\">Eins</a></li><li><a href=\"ch2.xhtml#x\">Zwei</a></li></ol></nav></body></html>";
        List<String[]> t2 = parseToc(nav, true, "OEBPS");
        assert t2.size() == 2 && t2.get(1)[0].equals("Zwei") && t2.get(1)[1].equals("OEBPS/ch2.xhtml") : t2.size();
        assert resolve("a/b", "../../../c.html").equals("c.html");
        float[] p = unpackPos(packPos(7, .25f));
        assert p[0] == 7 && p[1] == .25f;
        assert unpackPos("müll")[0] == 0 && unpackPos(null)[0] == 0;
        System.out.println("BookLogic OK");
    }
}
