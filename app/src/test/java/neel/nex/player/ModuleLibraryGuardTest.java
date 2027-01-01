package neel.nex.player;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/** Guard: module library (8.0.6 BH/BI). The catalog syncs from
 *  the latest official release so new modules need no app
 *  update; one-tap install only for official-signed packages
 *  (consent dialog fallback otherwise), one-tap remove through
 *  the existing delete flow, downloads pinned to the repo. */
public class ModuleLibraryGuardTest {

    private static String read(String rel) throws Exception {
        String[] candidates = {rel, "app/" + rel, "../app/" + rel};
        for (String c : candidates) {
            File f = new File(c);
            if (f.isFile()) return new String(
                    Files.readAllBytes(f.toPath()),
                    StandardCharsets.UTF_8);
        }
        fail("cannot locate " + rel);
        return "";
    }

    private static final String RELEASE =
            "{\"tag_name\":\"v1\",\"assets\":["
            + "{\"name\":\"vault-1.0.8.nx\",\"size\":1234567,"
            + "\"browser_download_url\":\"https://github.com/"
            + "OverhaulxNeel/NexPlayerModules/releases/download/"
            + "v1/vault-1.0.8.nx\"},"
            + "{\"name\":\"brand-new-2.0.nx\",\"size\":2048,"
            + "\"browser_download_url\":\"https://github.com/"
            + "OverhaulxNeel/NexPlayerModules/releases/download/"
            + "v1/brand-new-2.0.nx\"},"
            + "{\"name\":\"evil-9.9.nx\",\"size\":1,"
            + "\"browser_download_url\":\"https://example.com/"
            + "evil-9.9.nx\"},"
            + "{\"name\":\"notes.txt\",\"size\":1,"
            + "\"browser_download_url\":\"https://github.com/"
            + "OverhaulxNeel/NexPlayerModules/releases/download/"
            + "v1/notes.txt\"}]}";

    private static final String README =
            "## Modules\n\n"
            + "### Vault 1.0.8 — `vault-1.0.8.nx`\n\n"
            + "Private vault for files. Needs NexPlayer 5.1.0 "
            + "or later.\n\n"
            + "## Install\n\nDownload it.\n";

    @Test public void catalogMergesReleaseAndReadme()
            throws Exception {
        ModuleLibrary.Catalog c =
                ModuleLibrary.parse(RELEASE, README);
        // Foreign-host and non-.nx assets never list.
        assertEquals(2, c.entries.size());
        ModuleLibrary.Entry vault = c.entries.get(1);
        assertEquals("Vault", vault.name);
        assertEquals("1.0.8", vault.version);
        assertEquals(1234567, vault.size);
        assertEquals("5.1.0", vault.needs);
        assertTrue(vault.description.contains("Private vault"));
        // A module only in the release still lists: no app
        // update needed for a new module to appear.
        ModuleLibrary.Entry fresh = c.entries.get(0);
        assertEquals("Brand New", fresh.name);
        assertEquals("2.0", fresh.version);
    }

    @Test public void searchAndVersions() throws Exception {
        ModuleLibrary.Catalog c =
                ModuleLibrary.parse(RELEASE, README);
        ModuleLibrary.Entry vault = c.entries.get(1);
        assertTrue(ModuleLibrary.matches(vault, ""));
        assertTrue(ModuleLibrary.matches(vault, "vault private"));
        assertTrue(ModuleLibrary.matches(vault, "VAULT"));
        assertFalse(ModuleLibrary.matches(vault, "subtitle"));
        assertTrue(ModuleLibrary.compareVersions("1.0.8", "1.0.7") > 0);
        assertTrue(ModuleLibrary.compareVersions("2.0", "1.9.9") > 0);
        assertEquals(0, ModuleLibrary.compareVersions("1.0", "1.0.0"));
        assertEquals("1.2 MB", ModuleLibrary.formatSize(1234567));
        assertEquals("2.0 KB", ModuleLibrary.formatSize(2048));
    }

    @Test public void downloadUrlPinned() {
        assertTrue(ModuleLibrary.isOfficialDownload(
                "https://github.com/OverhaulxNeel/"
                + "NexPlayerModules/releases/download/v1/x-1.nx"));
        assertFalse(ModuleLibrary.isOfficialDownload(
                "http://github.com/OverhaulxNeel/"
                + "NexPlayerModules/releases/download/v1/x-1.nx"));
        assertFalse(ModuleLibrary.isOfficialDownload(
                "https://github.com/SomeoneElse/"
                + "NexPlayerModules/releases/download/v1/x-1.nx"));
        assertFalse(ModuleLibrary.isOfficialDownload(
                "https://github.com/OverhaulxNeel/"
                + "NexPlayerModules/releases/download/../x-1.nx"));
        // Encoded traversal and userinfo smuggling refused.
        assertFalse(ModuleLibrary.isOfficialDownload(
                "https://github.com/OverhaulxNeel/"
                + "NexPlayerModules/releases/download/"
                + "%2e%2e/%2e%2e/x-1.nx"));
        assertFalse(ModuleLibrary.isOfficialDownload(
                "https://github.com@evil.example/OverhaulxNeel/"
                + "NexPlayerModules/releases/download/v1/x-1.nx"));
    }

    @Test public void duplicatesAndBadSizesNeverList()
            throws Exception {
        String json = "{\"tag_name\":\"v1\",\"assets\":["
                + "{\"name\":\"cast-3.0.2.nx\",\"size\":100,"
                + "\"browser_download_url\":\"https://github.com/"
                + "OverhaulxNeel/NexPlayerModules/releases/download/"
                + "v1/cast-3.0.2.nx\"},"
                + "{\"name\":\"cast-3.0.2.nx\",\"size\":100,"
                + "\"browser_download_url\":\"https://github.com/"
                + "OverhaulxNeel/NexPlayerModules/releases/download/"
                + "v1/cast-3.0.2.nx\"},"
                + "{\"name\":\"huge-1.0.nx\",\"size\":999999999,"
                + "\"browser_download_url\":\"https://github.com/"
                + "OverhaulxNeel/NexPlayerModules/releases/download/"
                + "v1/huge-1.0.nx\"}]}";
        ModuleLibrary.Catalog c = ModuleLibrary.parse(json, "");
        assertEquals(1, c.entries.size());
        assertEquals("Cast", c.entries.get(0).name);
        // Search covers file name and version too.
        assertTrue(ModuleLibrary.matches(c.entries.get(0),
                "cast-3.0.2.nx"));
        assertTrue(ModuleLibrary.matches(c.entries.get(0), "3.0.2"));
    }

    @Test public void uiTabsSearchAndConsentReuse()
            throws Exception {
        String layout = read(
                "src/main/res/layout/activity_modules.xml");
        assertTrue(layout.contains("@+id/tabInstalled"));
        assertTrue(layout.contains("@+id/tabBrowse"));
        assertTrue(layout.contains("@+id/moduleSearch"));
        assertTrue(layout.contains("@+id/moduleRefresh"));
        // Install-from-file stays available on Installed.
        assertTrue(layout.contains("@+id/moduleAdd"));
        String activity = read("src/main/java/neel/nex/player/"
                + "ModulesActivity.java");
        // Auto-sync on Browse, force on refresh.
        assertTrue(activity.contains("maybeSync(false)"));
        assertTrue(activity.contains("maybeSync(true)"));
        // One-tap install only when official-signed; anything
        // else falls back to inspect + consent dialog.
        assertTrue(activity.contains("ModuleLoader.inspect(bytes)"));
        assertTrue(activity.contains(
                "ModuleLoader.isOfficial(p.fingerprint)"));
        assertTrue(activity.contains(
                "warnAndInstall(bytes, p, old, corrupt)"));
        // One-tap remove reuses the onRemove delete flow.
        assertTrue(activity.contains("confirmDelete(installed)"));
        assertTrue(activity.contains("R.string.library_remove"));
        // Visit repo is gone: the Library tab replaces it.
        assertFalse(layout.contains("moduleVisitRepo"));
        assertFalse(activity.contains("moduleVisitRepo"));
        String library = read("src/main/java/neel/nex/player/"
                + "ModuleLibrary.java");
        assertTrue(library.contains("releases/latest"));
        assertTrue(library.contains("NxPackage.MAX_BYTES"));
    }

    @Test public void allNineLocalesCarryLibraryStrings()
            throws Exception {
        String[] folders = {"values", "values-ru", "values-in",
                "values-bn", "values-hi", "values-es",
                "values-pt-rBR", "values-tr", "values-ar"};
        String[] keys = {"library_tab_browse", "library_install",
                "library_update", "library_installed",
                "library_remove", "library_search_hint",
                "library_sync_failed"};
        for (String folder : folders) {
            String xml = read("src/main/res/" + folder
                    + "/strings_library.xml");
            for (String key : keys)
                assertTrue(folder + " missing " + key,
                        xml.contains("name=\"" + key + "\""));
        }
    }

    @Test public void bjReadmeFallbackCatalog() {
        // BJ: api.github.com down/rate-limited must not blank
        // the Library — README alone builds the catalog.
        ModuleLibrary.Catalog c =
                ModuleLibrary.parseReadmeCatalog(README);
        assertEquals(1, c.entries.size());
        ModuleLibrary.Entry vault = c.entries.get(0);
        assertEquals("Vault", vault.name);
        assertEquals("1.0.8", vault.version);
        assertEquals("5.1.0", vault.needs);
        assertEquals(0, vault.size); // unknown until download
        assertTrue(vault.url.endsWith(
                "/releases/latest/download/vault-1.0.8.nx"));
        assertTrue(ModuleLibrary.isOfficialDownload(vault.url));
        assertEquals(0,
                ModuleLibrary.parseReadmeCatalog("").entries.size());
        String library;
        try {
            library = read("src/main/java/neel/nex/player/"
                    + "ModuleLibrary.java");
        } catch (Exception e) { throw new AssertionError(e); }
        assertTrue(library.contains("parseReadmeCatalog(readme)"));
        assertTrue(library.contains("throw apiError"));
    }
}
