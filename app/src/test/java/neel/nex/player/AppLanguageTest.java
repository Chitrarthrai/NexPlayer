package neel.nex.player;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Test;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import java.io.File;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import javax.xml.parsers.DocumentBuilderFactory;

/** Unit tests for AppLanguage and Russian, Indonesian, Bangla, Hindi, Spanish, Portuguese-BR, Turkish and Arabic localization completeness. */
public class AppLanguageTest {

    private static File resDir(String sub) {
        String[] candidates = {
                "src/main/res/" + sub,
                "app/src/main/res/" + sub,
                "../app/src/main/res/" + sub
        };
        for (String c : candidates) {
            File f = new File(c);
            if (f.isDirectory()) return f;
        }
        fail("cannot locate res/" + sub);
        return null;
    }

    @Test public void normalizeAndLabels() {
        assertEquals(AppLanguage.SYSTEM, AppLanguage.normalize(null));
        assertEquals(AppLanguage.SYSTEM, AppLanguage.normalize(""));
        assertEquals(AppLanguage.SYSTEM, AppLanguage.normalize("system"));
        assertEquals(AppLanguage.SYSTEM, AppLanguage.normalize("de"));
        assertEquals(AppLanguage.EN, AppLanguage.normalize("en"));
        assertEquals(AppLanguage.EN, AppLanguage.normalize("en-US"));
        assertEquals(AppLanguage.RU, AppLanguage.normalize("ru"));
        assertEquals(AppLanguage.RU, AppLanguage.normalize("ru-RU"));
        assertEquals(AppLanguage.RU, AppLanguage.normalize("RU_ru"));
        assertEquals(AppLanguage.IN, AppLanguage.normalize("in"));
        assertEquals(AppLanguage.IN, AppLanguage.normalize("id"));
        assertEquals(AppLanguage.IN, AppLanguage.normalize("id-ID"));
        assertEquals(AppLanguage.IN, AppLanguage.normalize("IN_id"));
        assertEquals(AppLanguage.BN, AppLanguage.normalize("bn"));
        assertEquals(AppLanguage.BN, AppLanguage.normalize("bn-BD"));
        assertEquals(AppLanguage.HI, AppLanguage.normalize("hi-IN"));
        assertEquals(AppLanguage.ES, AppLanguage.normalize("es-ES"));
        assertEquals(AppLanguage.PT_BR, AppLanguage.normalize("pt"));
        assertEquals(AppLanguage.PT_BR, AppLanguage.normalize("pt-BR"));
        assertEquals(AppLanguage.TR, AppLanguage.normalize("tr-TR"));
        assertEquals(AppLanguage.AR, AppLanguage.normalize("ar-EG"));

        assertEquals(0, AppLanguage.indexOf("system"));
        assertEquals(1, AppLanguage.indexOf("en"));
        assertEquals(2, AppLanguage.indexOf("ru"));
        assertEquals(3, AppLanguage.indexOf("in"));
        assertEquals(4, AppLanguage.indexOf("bn"));
        assertEquals(5, AppLanguage.indexOf("hi"));
        assertEquals(6, AppLanguage.indexOf("es"));
        assertEquals(7, AppLanguage.indexOf("pt-BR"));
        assertEquals(8, AppLanguage.indexOf("tr"));
        assertEquals(9, AppLanguage.indexOf("ar"));

        assertEquals(R.string.settings_app_lang_system, AppLanguage.labelRes("system"));
        assertEquals(R.string.settings_app_lang_en, AppLanguage.labelRes("en"));
        assertEquals(R.string.settings_app_lang_ru, AppLanguage.labelRes("ru"));
        assertEquals(R.string.settings_app_lang_in, AppLanguage.labelRes("in"));
        assertEquals(R.string.settings_app_lang_bn, AppLanguage.labelRes("bn"));
        assertEquals(R.string.settings_app_lang_hi, AppLanguage.labelRes("hi"));
        assertEquals(R.string.settings_app_lang_es, AppLanguage.labelRes("es"));
        assertEquals(R.string.settings_app_lang_pt_br, AppLanguage.labelRes("pt-BR"));
        assertEquals(R.string.settings_app_lang_tr, AppLanguage.labelRes("tr"));
        assertEquals(R.string.settings_app_lang_ar, AppLanguage.labelRes("ar"));
    }

    @Test public void russianStringsCompleteAndValid() throws Exception {
        File enDir = resDir("values");
        File ruDir = resDir("values-ru");
        File[] enFiles = enDir.listFiles((d, name) -> name.startsWith("strings") && name.endsWith(".xml"));
        assertTrue(enFiles != null && enFiles.length > 0);

        DocumentBuilderFactory dbf = DocumentBuilderFactory.newInstance();
        int checkedStrings = 0;
        int checkedPlurals = 0;

        for (File enFile : enFiles) {
            File ruFile = new File(ruDir, enFile.getName());
            assertTrue("Missing values-ru/" + enFile.getName(), ruFile.isFile());

            Document enDoc = dbf.newDocumentBuilder().parse(enFile);
            Document ruDoc = dbf.newDocumentBuilder().parse(ruFile);

            Set<String> ruStrings = new HashSet<>();
            NodeList ruStrNodes = ruDoc.getElementsByTagName("string");
            for (int i = 0; i < ruStrNodes.getLength(); i++) {
                ruStrings.add(((Element) ruStrNodes.item(i)).getAttribute("name"));
            }

            NodeList enStrNodes = enDoc.getElementsByTagName("string");
            for (int i = 0; i < enStrNodes.getLength(); i++) {
                Element el = (Element) enStrNodes.item(i);
                if ("false".equals(el.getAttribute("translatable"))) continue;
                String name = el.getAttribute("name");
                assertTrue("Missing Russian string " + name + " in " + enFile.getName(),
                        ruStrings.contains(name));
                checkedStrings++;
            }

            Map<String, Set<String>> ruPlurals = new HashMap<>();
            NodeList ruPlNodes = ruDoc.getElementsByTagName("plurals");
            for (int i = 0; i < ruPlNodes.getLength(); i++) {
                Element pl = (Element) ruPlNodes.item(i);
                Set<String> qs = new HashSet<>();
                NodeList items = pl.getElementsByTagName("item");
                for (int j = 0; j < items.getLength(); j++) {
                    qs.add(((Element) items.item(j)).getAttribute("quantity"));
                }
                ruPlurals.put(pl.getAttribute("name"), qs);
            }

            NodeList enPlNodes = enDoc.getElementsByTagName("plurals");
            for (int i = 0; i < enPlNodes.getLength(); i++) {
                String name = ((Element) enPlNodes.item(i)).getAttribute("name");
                Set<String> qs = ruPlurals.get(name);
                assertTrue("Missing Russian plurals " + name + " in " + enFile.getName(), qs != null);
                for (String q : new String[]{"one", "few", "many", "other"}) {
                    assertTrue("Russian plurals " + name + " missing quantity " + q, qs.contains(q));
                }
                checkedPlurals++;
            }
        }
        assertTrue("Expected > 900 strings checked", checkedStrings > 900);
        assertTrue("Expected >= 11 plurals checked", checkedPlurals >= 11);
    }

    @Test public void indonesianStringsCompleteAndValid() throws Exception {
        File enDir = resDir("values");
        File inDir = resDir("values-in");
        File[] enFiles = enDir.listFiles((d, name) -> name.startsWith("strings") && name.endsWith(".xml"));
        assertTrue(enFiles != null && enFiles.length > 0);

        DocumentBuilderFactory dbf = DocumentBuilderFactory.newInstance();
        int checkedStrings = 0;
        int checkedPlurals = 0;

        for (File enFile : enFiles) {
            File inFile = new File(inDir, enFile.getName());
            assertTrue("Missing values-in/" + enFile.getName(), inFile.isFile());

            Document enDoc = dbf.newDocumentBuilder().parse(enFile);
            Document inDoc = dbf.newDocumentBuilder().parse(inFile);

            Set<String> inStrings = new HashSet<>();
            NodeList inStrNodes = inDoc.getElementsByTagName("string");
            for (int i = 0; i < inStrNodes.getLength(); i++) {
                inStrings.add(((Element) inStrNodes.item(i)).getAttribute("name"));
            }

            NodeList enStrNodes = enDoc.getElementsByTagName("string");
            for (int i = 0; i < enStrNodes.getLength(); i++) {
                Element el = (Element) enStrNodes.item(i);
                if ("false".equals(el.getAttribute("translatable"))) continue;
                String name = el.getAttribute("name");
                assertTrue("Missing Indonesian string " + name + " in " + enFile.getName(),
                        inStrings.contains(name));
                checkedStrings++;
            }

            Map<String, Set<String>> inPlurals = new HashMap<>();
            NodeList inPlNodes = inDoc.getElementsByTagName("plurals");
            for (int i = 0; i < inPlNodes.getLength(); i++) {
                Element pl = (Element) inPlNodes.item(i);
                Set<String> qs = new HashSet<>();
                NodeList items = pl.getElementsByTagName("item");
                for (int j = 0; j < items.getLength(); j++) {
                    qs.add(((Element) items.item(j)).getAttribute("quantity"));
                }
                inPlurals.put(pl.getAttribute("name"), qs);
            }

            NodeList enPlNodes = enDoc.getElementsByTagName("plurals");
            for (int i = 0; i < enPlNodes.getLength(); i++) {
                String name = ((Element) enPlNodes.item(i)).getAttribute("name");
                Set<String> qs = inPlurals.get(name);
                assertTrue("Missing Indonesian plurals " + name + " in " + enFile.getName(), qs != null);
                for (String q : new String[]{"other"}) {
                    assertTrue("Indonesian plurals " + name + " missing quantity " + q, qs.contains(q));
                }
                checkedPlurals++;
            }
        }
        assertTrue("Expected > 900 strings checked", checkedStrings > 900);
        assertTrue("Expected >= 11 plurals checked", checkedPlurals >= 11);
    }
    @Test public void banglaHindiSpanishPortugueseTurkishArabicComplete() throws Exception {
        String[] dirs = {"values-bn", "values-hi", "values-es",
                "values-pt-rBR", "values-tr", "values-ar"};
        File enDir = resDir("values");
        File[] enFiles = enDir.listFiles((d, name) -> name.startsWith("strings") && name.endsWith(".xml"));
        assertTrue(enFiles != null && enFiles.length > 0);
        DocumentBuilderFactory dbf = DocumentBuilderFactory.newInstance();
        for (String dir : dirs) {
            File locDir = resDir(dir);
            int checkedStrings = 0;
            int checkedPlurals = 0;
            for (File enFile : enFiles) {
                File locFile = new File(locDir, enFile.getName());
                assertTrue("Missing " + dir + "/" + enFile.getName(), locFile.isFile());
                Document enDoc = dbf.newDocumentBuilder().parse(enFile);
                Document locDoc = dbf.newDocumentBuilder().parse(locFile);
                Set<String> locStrings = new HashSet<>();
                NodeList locStrNodes = locDoc.getElementsByTagName("string");
                for (int i = 0; i < locStrNodes.getLength(); i++) {
                    locStrings.add(((Element) locStrNodes.item(i)).getAttribute("name"));
                }
                NodeList enStrNodes = enDoc.getElementsByTagName("string");
                for (int i = 0; i < enStrNodes.getLength(); i++) {
                    Element el = (Element) enStrNodes.item(i);
                    if ("false".equals(el.getAttribute("translatable"))) continue;
                    String name = el.getAttribute("name");
                    assertTrue("Missing " + dir + " string " + name + " in " + enFile.getName(),
                            locStrings.contains(name));
                    checkedStrings++;
                }
                Set<String> locPlurals = new HashSet<>();
                NodeList locPlNodes = locDoc.getElementsByTagName("plurals");
                for (int i = 0; i < locPlNodes.getLength(); i++) {
                    locPlurals.add(((Element) locPlNodes.item(i)).getAttribute("name"));
                }
                NodeList enPlNodes = enDoc.getElementsByTagName("plurals");
                for (int i = 0; i < enPlNodes.getLength(); i++) {
                    String name = ((Element) enPlNodes.item(i)).getAttribute("name");
                    assertTrue("Missing " + dir + " plurals " + name, locPlurals.contains(name));
                    checkedPlurals++;
                }
            }
            assertTrue(dir + " expected > 900 strings", checkedStrings > 900);
            assertTrue(dir + " expected >= 11 plurals", checkedPlurals >= 11);
        }
    }
}
